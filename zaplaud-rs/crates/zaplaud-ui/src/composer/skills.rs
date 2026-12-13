use super::{Action, AppSnapshot, AppWindow, ComposerState, LocalStateStore, strings, update_ui};
use crate::SkillRow;
use slint::{ComponentHandle, ModelRc, VecModel};
use tokio::{sync::mpsc::UnboundedSender, task::JoinHandle};
use zaplaud_core::{
    Error,
    api::{HabblaudApi, Skill},
    model::{ReadingState, SessionKey},
    rules::{composer::can_send, utf16_len},
};
use zaplaud_store::SkillHistory;

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Target {
    key: SessionKey,
    agent: String,
    session: String,
}

fn target(reading: &ReadingState, key: &SessionKey) -> Option<Target> {
    let item = reading.sessions.iter().find(|item| &item.key == key)?;
    let agent = item.agent_id.as_ref()?;
    let session = item.server_session_id.as_ref()?;
    (key.provider == "omp" && !item.sub && item.skills_available && !session.is_empty()
        && can_send(reading, true, true, key, agent))
    .then(|| Target { key: key.clone(), agent: agent.clone(), session: session.clone() })
}

fn context(snapshot: &AppSnapshot) -> Option<(Target, HabblaudApi)> {
    let key = &snapshot.selected.as_ref()?.key;
    let server = snapshot.servers.iter().find(|s| s.api.origin() == key.origin && !s.needs_login)?;
    Some((target(&server.reading, key)?, server.api.clone()))
}

fn insert(name: &str, draft: &str, slash: bool) -> Result<String, usize> {
    let draft = if slash { draft.strip_prefix('/').unwrap_or(draft) } else { draft };
    let len = "Use skill://\n".len() + utf16_len(name) + utf16_len(draft);
    if len > 20_000 {
        return Err(len);
    }
    Ok(format!("Use skill://{name}\n{draft}"))
}

pub(super) enum Input {
    Open(String, bool),
    Close,
    Retry,
    Filter(String),
    Toggle(String),
    Pick(Option<String>, String, String),
    Remember(SessionKey, String),
    Loaded(u64, Result<(Vec<Skill>, SkillHistory), Error>),
}

pub(super) fn bind(window: &AppWindow, global: &ComposerState<'_>, actions: &UnboundedSender<Action>) {
    global.set_skills_title(strings::SKILLS_TITLE.into());
    global.set_skills_search(strings::SKILLS_SEARCH.into());
    global.set_skills_empty(strings::SKILLS_EMPTY.into());
    global.set_skills_error_label(strings::SKILLS_ERROR.into());
    global.set_skills_retry_label(strings::SKILLS_RETRY.into());
    global.set_skills_favorite_label(strings::SKILLS_FAVORITE.into());
    global.set_skills_unfavorite_label(strings::SKILLS_UNFAVORITE.into());
    let tx = actions.clone();
    let weak = window.as_weak();
    global.on_skills_show(move |key, slash| {
        let Some(window) = weak.upgrade() else { return; };
        let global = window.global::<ComposerState>();
        if !global.get_skills_enabled() || global.get_skills_open() || global.get_loading() || global.get_sending() || key.is_empty() {
            return;
        }
        if tx.send(Action::Skills(Input::Open(key.into(), slash))).is_ok() {
            global.set_skills_loading(true);
            global.set_skills_error(false);
            global.set_skills_limit("".into());
            global.set_skill_rows(ModelRc::default());
            global.set_skills_open(true);
        }
    });
    let tx = actions.clone();
    global.on_skills_dismiss(move || { let _ = tx.send(Action::Skills(Input::Close)); });
    let tx = actions.clone();
    global.on_skills_retry(move || { let _ = tx.send(Action::Skills(Input::Retry)); });
    let tx = actions.clone();
    global.on_skills_filter(move |q| { let _ = tx.send(Action::Skills(Input::Filter(q.into()))); });
    let tx = actions.clone();
    global.on_skills_toggle(move |name| { let _ = tx.send(Action::Skills(Input::Toggle(name.into()))); });
    let tx = actions.clone();
    global.on_skills_pick(move |name, draft, key| {
        let name = (!name.is_empty()).then(|| name.into());
        let _ = tx.send(Action::Skills(Input::Pick(name, draft.into(), key.into())));
    });
}

#[derive(Default)]
pub(super) struct Picker {
    context: Option<(Target, HabblaudApi)>,
    open: bool,
    slash: bool,
    query: String,
    catalog: Vec<Skill>,
    history: SkillHistory,
    generation: u64,
    request: Option<JoinHandle<()>>,
}

impl Picker {
    pub(super) fn sync(&mut self, weak: &slint::Weak<AppWindow>, snapshot: &AppSnapshot) {
        let next = context(snapshot);
        if next.as_ref().map(|(t, _)| t) == self.context.as_ref().map(|(t, _)| t) {
            return;
        }
        self.close();
        let enabled = next.is_some();
        self.context = next;
        update_ui(weak, move |w| {
            let global = w.global::<ComposerState>();
            global.set_skills_open(false);
            global.set_skills_enabled(enabled);
            global.set_skill_rows(ModelRc::default());
        });
    }

    fn close(&mut self) {
        self.generation = self.generation.wrapping_add(1);
        if let Some(job) = self.request.take() { job.abort(); }
        self.open = false;
        self.query.clear();
        self.catalog.clear();
        self.history = SkillHistory::default();
    }

    fn accepts(&self, generation: u64) -> bool {
        self.open && self.generation == generation
    }

    fn publish_rows(&self, weak: &slint::Weak<AppWindow>) {
        let rows = rows(&self.catalog, &self.history, &self.query);
        update_ui(weak, move |w| {
            let global = w.global::<ComposerState>();
            if global.get_skills_open() {
                global.set_skill_rows(ModelRc::new(VecModel::from(rows)));
            }
        });
    }

    fn load(&mut self, weak: &slint::Weak<AppWindow>, tx: &UnboundedSender<Action>, store: &LocalStateStore) {
        let Some((target, api)) = self.context.clone() else { return; };
        if let Some(job) = self.request.take() { job.abort(); }
        self.catalog.clear();
        self.generation = self.generation.wrapping_add(1);
        let generation = self.generation;
        let tx = tx.clone();
        let store = store.clone();
        update_ui(weak, |w| {
            let global = w.global::<ComposerState>();
            global.set_skill_rows(ModelRc::default());
            global.set_skills_loading(true);
            global.set_skills_error(false);
            global.set_skills_limit("".into());
        });
        self.request = Some(tokio::spawn(async move {
            let result = async {
                let skills = api.skills(&target.agent, &target.session).await?;
                let history = tokio::task::spawn_blocking(move || store.skill_history(&target.key).unwrap_or_default()).await.unwrap_or_default();
                Ok((skills, history))
            }.await;
            let _ = tx.send(Action::Skills(Input::Loaded(generation, result)));
        }));
    }

    pub(super) async fn handle(&mut self, input: Input, weak: &slint::Weak<AppWindow>, tx: &UnboundedSender<Action>, store: &LocalStateStore, available: bool) {
        match input {
            Input::Close => self.close(),
            Input::Remember(key, name) => {
                let store = store.clone();
                let _ = tokio::task::spawn_blocking(move || store.update_skill_history(&key, |h| h.select(name))).await;
            }
            Input::Open(key, slash) if available && !self.open && self.context.as_ref().is_some_and(|(t, _)| SessionKey::deserialize(&key).ok().as_ref() == Some(&t.key)) => {
                self.open = true;
                self.slash = slash;
                self.load(weak, tx, store);
            }
            Input::Open(..) if !self.open => update_ui(weak, |w| {
                let global = w.global::<ComposerState>();
                global.set_skills_open(false);
                global.set_skills_focus(!global.get_skills_focus());
            }),
            Input::Retry if self.open && self.request.is_none() => self.load(weak, tx, store),
            Input::Filter(query) if self.open => {
                self.query = query;
                self.publish_rows(weak);
            }
            Input::Loaded(generation, result) if self.accepts(generation) => {
                self.request = None;
                match result {
                    Ok((catalog, history)) => {
                        self.catalog = catalog;
                        self.history = history;
                        self.publish_rows(weak);
                        update_ui(weak, |w| w.global::<ComposerState>().set_skills_loading(false));
                    }
                    Err(error) => {
                        let changed = matches!(error, Error::Api { status: 409, code: Some(code), .. } if code == "session_changed");
                        update_ui(weak, move |w| {
                            let global = w.global::<ComposerState>();
                            global.set_skills_loading(false);
                            global.set_skills_error_label(if changed { strings::SESSION_CHANGED } else { strings::SKILLS_ERROR }.into());
                            global.set_skills_error(true);
                        });
                    }
                }
            }
            Input::Toggle(name) if self.open && self.catalog.iter().any(|s| s.name == name) => {
                let Some((target, _)) = &self.context else { return; };
                let key = target.key.clone();
                let store = store.clone();
                if let Ok(Ok(history)) = tokio::task::spawn_blocking(move || store.update_skill_history(&key, |h| h.toggle(name))).await {
                    self.history = history;
                    self.publish_rows(weak);
                } else {
                    update_ui(weak, |w| w.global::<ComposerState>().set_skills_error(true));
                }
            }
            Input::Pick(name, draft, draft_key) if available && self.open => {
                let Some((target, _)) = &self.context else { return; };
                if SessionKey::deserialize(&draft_key).ok().as_ref() != Some(&target.key) { return; }
                let skill = match name {
                    Some(name) => self.catalog.iter().find(|skill| skill.name == name),
                    None => matching(&self.catalog, &self.history, &self.query).next().map(|(skill, _)| skill),
                };
                let Some(skill) = skill else { return; };
                let name = skill.name.clone();
                let text = match insert(&name, &draft, self.slash) {
                    Ok(text) => text,
                    Err(len) => {
                        update_ui(weak, move |w| w.global::<ComposerState>().set_skills_limit(format!("{len}/20000").into()));
                        return;
                    }
                };
                let key = target.key.clone();
                let tx = tx.clone();
                self.close();
                update_ui(weak, move |w| {
                    let global = w.global::<ComposerState>();
                    if !global.get_skills_open() { return; }
                    global.set_skills_open(false);
                    global.set_skills_focus(!global.get_skills_focus());
                    if global.get_draft_key().as_str() != draft_key || global.get_text().as_str() != draft { return; }
                    global.set_text(text.clone().into());
                    global.set_input_revision(global.get_input_revision().wrapping_add(1));
                    global.invoke_edited(text.into());
                    let _ = tx.send(Action::Skills(Input::Remember(key, name)));
                });
            }
            _ => {}
        }
    }
}

fn matching<'a>(
    catalog: &'a [Skill],
    history: &'a SkillHistory,
    query: &str,
) -> impl Iterator<Item = (&'a Skill, &'static str)> + use<'a> {
    let query = query.trim().to_lowercase();
    let find = |name: &String| catalog.iter().find(move |skill| &skill.name == name);
    history
        .favorites
        .iter()
        .filter_map(find)
        .map(|skill| (skill, strings::SKILLS_FAVORITES))
        .chain(
            history
                .recent
                .iter()
                .filter_map(find)
                .map(|skill| (skill, strings::SKILLS_RECENT)),
        )
        .chain(
            catalog
                .iter()
                .filter(|skill| {
                    !history.favorites.contains(&skill.name) && !history.recent.contains(&skill.name)
                })
                .map(|skill| (skill, "")),
        )
        .filter(move |(skill, _)| {
            query.is_empty()
                || skill.name.to_lowercase().contains(&query)
                || skill
                    .description
                    .as_ref()
                    .is_some_and(|d| d.to_lowercase().contains(&query))
        })
}

fn rows(catalog: &[Skill], history: &SkillHistory, query: &str) -> Vec<SkillRow> {
    let mut previous = "";
    matching(catalog, history, query).filter_map(|(skill, group)| {
        let section = if group != previous { group } else { "" };
        previous = group;
        Some(SkillRow {
            name: skill.name.as_str().into(),
            description: skill.description.as_deref().unwrap_or("").into(),
            section: section.into(),
            favorite: history.favorites.contains(&skill.name),
        })
    }).collect()
}

impl Drop for Picker {
    fn drop(&mut self) { self.close(); }
}

#[cfg(test)]
mod tests {
    use super::*;
    use zaplaud_core::model::SessionItem;

    #[test]
    fn skill_reference_preserves_draft_and_enforces_utf16_limit() {
        assert_eq!(insert("time/ação", "", false), Ok("Use skill://time/ação\n".into()));
        assert_eq!(insert("time/ação", "/argumento 😀\nsegunda linha", true), Ok("Use skill://time/ação\nargumento 😀\nsegunda linha".into()));
        assert_eq!(insert("skill", "/literal", false), Ok("Use skill://skill\n/literal".into()));
        let draft = "😀".repeat((20_000 - 14) / 2);
        assert_eq!(insert("a", &draft, false).unwrap().encode_utf16().count(), 20_000);
        assert_eq!(insert("a", &(draft + "é"), false), Err(20_001));
    }

    #[test]
    fn skill_catalog_filters_history_and_searches_unicode_description() {
        let catalog = [
            Skill { name: "time/ação".into(), description: Some("Revisão técnica".into()) },
            Skill { name: "outra".into(), description: None },
        ];
        let history = SkillHistory {
            favorites: vec!["não-existe".into(), "outra".into()],
            recent: vec!["outra".into(), "time/ação".into()],
        };
        let all = rows(&catalog, &history, "");
        assert_eq!(all.iter().map(|r| (r.name.as_str(), r.section.as_str(), r.favorite)).collect::<Vec<_>>(),
            [("outra", strings::SKILLS_FAVORITES, true), ("outra", strings::SKILLS_RECENT, true), ("time/ação", "", false)]);
        assert_eq!(rows(&catalog, &history, " TÉCNICA ")[0].name, "time/ação");
        assert!(rows(&catalog, &history, "não-existe").is_empty());
    }

    #[test]
    fn skill_availability_requires_live_capable_authorized_main_session() {
        let key = SessionKey { provider: "omp".into(), account: "a".into(), session_id: "s".into(), origin: "https://test".into() };
        let item = SessionItem { key: key.clone(), agent_id: Some("agent".into()), server_session_id: Some("s".into()), can_message: true, skills_available: true, ..Default::default() };
        let mut reading = ReadingState { connection: "connected".into(), messages_allowed: true, message_guard: true,
            selected: Some(item.clone()), sessions: vec![item], ..Default::default() };
        assert_eq!(target(&reading, &key).unwrap().session, "s");
        reading.sessions[0].skills_available = false;
        assert!(target(&reading, &key).is_none());
        reading.sessions[0].skills_available = true;
        reading.sessions[0].sub = true;
        assert!(target(&reading, &key).is_none());
        reading.sessions[0].sub = false;
        reading.messages_allowed = false;
        assert!(target(&reading, &key).is_none());
        reading.messages_allowed = true;
        reading.connection = "disconnected".into();
        assert!(target(&reading, &key).is_none());
    }

    #[test]
    fn skill_picker_cancel_invalidates_late_results_without_editing_draft() {
        let mut picker = Picker::default();
        picker.open = true;
        picker.generation = 7;
        let draft = "/pedido";
        assert!(picker.accepts(7));
        picker.close();
        assert!(!picker.accepts(7));
        picker.open = true;
        assert!(!picker.accepts(7));
        assert_eq!(insert("a", draft, false), Ok("Use skill://a\n/pedido".into()));
    }
}
