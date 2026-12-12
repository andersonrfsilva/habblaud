//! Estado transitório das ações do elenco; nenhum POST é repetido automaticamente.
use crate::{
    Error,
    api::{CastSubmission, HabblaudApi, ResumeSession},
    model::{CastCatalog, CastChoice, CastJobs, SessionItem},
};
use std::collections::HashSet;

pub fn confirmation_target<'a>(
    target: &'a SessionItem,
    current: &SessionItem,
    origin: &str,
) -> Option<&'a SessionItem> {
    (target.key.origin == origin
        && target.key == current.key
        && target.agent_id == current.agent_id)
        .then_some(target)
}

#[derive(Clone, Debug, Default)]
pub struct State {
    pub availability: String,
    pub runtime: Option<String>,
    pub catalog: CastCatalog,
    pub characters: Vec<CastChoice>,
    pub jobs: CastJobs,
    pub result: String,
    /// Motivo que o servidor mandou ao recusar o pedido (4xx), para mostrar no lugar do texto genérico.
    pub result_detail: String,
    pub submitted_cast: Option<String>,
    pub pending_submission: bool,
    pub sending: bool,
}
impl State {
    pub async fn refresh(&mut self, api: &HabblaudApi, load_cast: bool) -> Result<(), Error> {
        match api.cast_jobs().await {
            Ok(jobs) => {
                self.availability = if jobs.available {
                    "available"
                } else {
                    "unavailable"
                }
                .into();
                if self.pending_submission {
                    let status = self
                        .submitted_cast
                        .as_ref()
                        .and_then(|id| jobs.jobs.get(id));
                    match status.map(String::as_str) {
                        Some("done" | "failed") | None => {
                            self.pending_submission = false;
                            if self.result == "pending" {
                                self.result = status.cloned().unwrap_or_else(|| "unknown".into());
                            }
                        }
                        _ => {}
                    }
                }
                self.jobs = jobs;
                if self.jobs.available && load_cast {
                    self.load(api).await?;
                }
                Ok(())
            }
            Err(error) => {
                self.runtime = None;
                self.availability = if matches!(error, Error::Api { status: 403, .. }) {
                    "forbidden"
                } else {
                    "offline"
                }
                .into();
                Err(error)
            }
        }
    }
    pub async fn load(&mut self, api: &HabblaudApi) -> Result<(), Error> {
        self.runtime = None;
        self.catalog = CastCatalog::default();
        self.catalog = api.cast_catalog().await?;
        self.runtime = self.catalog.runtime.clone();
        self.characters = api
            .cast()
            .await?
            .into_iter()
            .map(|member| member.choice)
            .collect();
        Ok(())
    }
    pub fn active_job(&self, id: &str) -> bool {
        self.jobs
            .jobs
            .get(id)
            .is_some_and(|s| matches!(s.as_str(), "queued" | "sent" | "waiting"))
    }
    pub fn should_poll(&self) -> bool {
        self.pending_submission || self.jobs.jobs.keys().any(|id| self.active_job(id))
    }
    pub fn free(
        &self,
        sessions: &[SessionItem],
        selected: Option<&SessionItem>,
    ) -> Option<&CastChoice> {
        let open: HashSet<&str> = sessions
            .iter()
            .filter(|s| s.agent_id.is_some())
            .filter_map(|s| s.cast.as_deref())
            .collect();
        let mut free = self
            .characters
            .iter()
            .filter(|c| !open.contains(c.id.as_str()) && !self.active_job(&c.id));
        let first = free.next()?;
        if let Some(owner) = selected.and_then(|session| session.cast.as_deref())
            && first.id != owner
            && let Some(choice) = free.find(|c| c.id == owner)
        {
            return Some(choice);
        }
        Some(first)
    }
    pub fn can_resume(&self, selected: &SessionItem) -> bool {
        crate::rules::composer::can_resume_cast(selected, self.runtime.as_deref())
    }
    pub fn can_dismiss(&self, selected: &SessionItem) -> bool {
        selected.agent_id.is_some()
            && selected.cast_opened
            && selected.cast.as_ref().is_some_and(|id| {
                id.starts_with("novo-") || self.characters.iter().any(|c| c.id == *id)
            })
    }
    pub fn picks_model(&self) -> bool {
        self.runtime.as_deref() == Some("zeroclaw") && self.catalog.models.len() > 1
    }
    pub fn default_model(&self, choice: &CastChoice) -> Option<&str> {
        choice
            .model
            .as_deref()
            .and_then(|value| {
                self.catalog
                    .models
                    .iter()
                    .find(|m| m.alias == value || m.model == value)
            })
            .map(|m| m.alias.as_str())
            .or(self.catalog.default_model.as_deref())
    }
    pub async fn submit(
        &mut self,
        api: &HabblaudApi,
        choice: &str,
        resume: Option<&SessionItem>,
        dismiss: Option<&str>,
        model: Option<&str>,
    ) -> Result<(), Error> {
        if resume.is_some_and(|session| !self.can_resume(session)) {
            return Err(Error::InvalidResponse("runtime da sessão"));
        }
        let resume = resume.map(|s| ResumeSession {
            room: s.resume_project().unwrap_or_default(),
            session: &s.key.session_id,
            account: &s.key.account,
        });
        let model = model.filter(|alias| {
            resume.is_none()
                && self.picks_model()
                && self.catalog.models.iter().any(|m| m.alias == *alias)
        });
        self.submit_request(async {
            if let Some(agent) = dismiss {
                api.dismiss_agent(agent).await
            } else if choice.is_empty() {
                api.new_cast(resume, model).await
            } else {
                api.start_cast(choice, resume, model).await
            }
        })
        .await
    }

    pub async fn submit_new_commandcode(&mut self, api: &HabblaudApi, cast: Option<&str>) -> Result<(), Error> {
        self.submit_request(api.new_commandcode_cast(cast)).await
    }

    async fn submit_request(
        &mut self,
        request: impl Future<Output = Result<CastSubmission, Error>>,
    ) -> Result<(), Error> {
        if self.sending {
            return Ok(());
        }
        self.sending = true;
        self.result.clear();
        self.result_detail.clear();
        let result = request.await;
        self.sending = false;
        match result {
            Ok(submission) => {
                self.submitted_cast = submission.cast;
                self.pending_submission = self.submitted_cast.is_some();
                self.result = if self.pending_submission {
                    "pending"
                } else {
                    "unknown"
                }
                .into();
                Ok(())
            }
            Err(error) => {
                if let Error::Api { status, detail, .. } = &error
                    && (400..=499).contains(status)
                    && *status != 401
                {
                    self.result_detail = detail.trim().to_owned();
                }
                self.result = match &error {
                    Error::Api { status: 409, .. } => "busy",
                    Error::Api { status: 403, .. } => "forbidden",
                    Error::Api {
                        status: 400..=499, ..
                    }
                    | Error::Unauthorized => "failed",
                    _ => "unknown",
                }
                .into();
                Err(error)
            }
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn poll_only_while_a_cast_job_is_active_or_awaiting_status() {
        let mut state = State::default();
        assert!(!state.should_poll());
        state.jobs.jobs.insert("cast".into(), "waiting".into());
        assert!(state.should_poll());
        state.jobs.jobs.insert("cast".into(), "done".into());
        assert!(!state.should_poll());
        state.pending_submission = true;
        assert!(state.should_poll());
    }
    #[test]
    fn resume_requires_matching_runtime_absolute_project_and_valid_id() {
        let mut item = SessionItem::default();
        item.key.provider = "omp".into();
        item.key.session_id = "abcde123-1234".into();
        item.project = Some("/project".into());
        let state = State {
            runtime: Some("omp".into()),
            ..State::default()
        };
        assert!(state.can_resume(&item));
        item.agent_id = Some("live".into());
        assert!(!state.can_resume(&item));
        item.agent_id = None;
        item.key.session_id = "invalid-session".into();
        assert!(!state.can_resume(&item));
    }
    #[test]
    fn choices_exclude_open_jobs_and_prioritize_owner() {
        let member = |id: &str| CastChoice {
            id: id.into(),
            name: id.into(),
            avatar: None,
            model: None,
        };
        let mut state = State {
            characters: vec![
                member("open"),
                member("busy"),
                member("free"),
                member("owner"),
            ],
            ..State::default()
        };
        state.jobs.jobs.insert("busy".into(), "waiting".into());
        let open = SessionItem {
            agent_id: Some("agent".into()),
            cast: Some("open".into()),
            ..SessionItem::default()
        };
        let selected = SessionItem {
            cast: Some("owner".into()),
            project: Some("/project".into()),
            ..SessionItem::default()
        };
        let sessions = [open];
        assert_eq!(state.free(&sessions, None).unwrap().id, "free");
        assert_eq!(state.free(&sessions, Some(&selected)).unwrap().id, "owner");
        state.jobs.jobs.insert("owner".into(), "queued".into());
        assert_eq!(state.free(&sessions, Some(&selected)).unwrap().id, "free");
        state.jobs.jobs.insert("free".into(), "sent".into());
        assert!(state.free(&sessions, Some(&selected)).is_none());
        assert!(state.free(&sessions, None).is_none());
    }
}
