use crate::{
    AppWindow, CastRow, CastState, ConversationState, Icons, ListState,
    feature::{AppSnapshot, FeatureContext},
    state::Event,
    strings, update_ui,
};
use slint::{ComponentHandle, ModelRc, VecModel};
use std::{sync::{Arc, atomic::{AtomicBool, Ordering}}, time::Duration};
use tokio::sync::{mpsc, watch};
use zaplaud_core::{
    Error,
    controller::cast::{State, confirmation_target},
    model::{CastChoice, SessionItem, SessionKey},
};

#[derive(Clone)]
enum Command {
    Start,
    NewCommandCode,
    Resume { key: SessionKey, from_list: bool },
    Dismiss { key: SessionKey, from_list: bool },
    Choose(String),
    Confirm(SessionKey),
    Close,
}
impl Command {
    fn picks_model(&self, state: &State, choice: Option<&CastChoice>) -> bool {
        matches!(self, Self::Start) && choice.is_some() && state.picks_model()
    }
}

struct LaunchGuard(Arc<AtomicBool>);
impl LaunchGuard {
    fn acquire(pending: &Arc<AtomicBool>) -> Option<Self> {
        (!pending.swap(true, Ordering::AcqRel)).then(|| Self(pending.clone()))
    }
}
impl Drop for LaunchGuard {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}
#[derive(Default)]
struct Dialog {
    choice: Option<CastChoice>,
    target: Option<SessionItem>,
    from_list: bool,
}
impl Dialog {
    fn current_target<'a>(
        &self,
        snapshot: &'a AppSnapshot,
        origin: &str,
    ) -> Option<&'a SessionItem> {
        let target = self.target.as_ref()?;
        let current = if self.from_list {
            list_target(snapshot, origin, &target.key)
        } else {
            snapshot.selected.as_ref()
        }?;
        confirmation_target(target, current, origin)?;
        Some(current)
    }
}

fn list_target<'a>(
    snapshot: &'a AppSnapshot,
    origin: &str,
    key: &SessionKey,
) -> Option<&'a SessionItem> {
    if key.origin != origin {
        return None;
    }
    snapshot
        .servers
        .iter()
        .find(|server| server.api.origin() == origin)?
        .reading
        .sessions
        .iter()
        .find(|session| session.key == *key)
}

fn dismissible(state: &State, session: &SessionItem) -> bool {
    !session.sub
        && state.can_dismiss(session)
        && !session
            .cast
            .as_deref()
            .is_some_and(|id| state.active_job(id))
}

enum ResumeRuntime {
    Ready(Option<String>),
    RetryAt(tokio::time::Instant),
}

impl ResumeRuntime {
    fn from_result(result: Result<Option<String>, Error>, now: tokio::time::Instant) -> Self {
        match result {
            Ok(runtime) => Self::Ready(runtime),
            Err(
                Error::Network(_)
                | Error::Api {
                    status: 408 | 429 | 500..=599,
                    ..
                },
            ) => Self::RetryAt(now + Duration::from_secs(15)),
            Err(_) => Self::Ready(None),
        }
    }

    fn retry_at(&self) -> Option<tokio::time::Instant> {
        match self {
            Self::Ready(_) => None,
            Self::RetryAt(at) => Some(*at),
        }
    }

    fn due(&self, now: tokio::time::Instant) -> bool {
        self.retry_at().is_some_and(|at| at <= now)
    }
}

pub fn setup(window: &AppWindow, context: &FeatureContext) {
    let global = window.global::<CastState>();
    global.set_resume_label(strings::CAST_RESUME.into());
    global.set_dismiss_label(strings::CAST_DISMISS.into());
    global.set_confirm_label(strings::CAST_CONFIRM.into());
    window
        .global::<ListState>()
        .set_cast_icon(window.global::<Icons>().get_ic_person_add());
    let (sender, mut receive) = mpsc::unbounded_channel();
    let pending = Arc::new(AtomicBool::new(false));
    let send = move |command| {
        let guard = match command {
            Command::Start | Command::NewCommandCode | Command::Resume { .. } => {
                let Some(guard) = LaunchGuard::acquire(&pending) else { return };
                Some(guard)
            }
            _ => None,
        };
        let _ = sender.send((command, guard));
    };
    let s = send.clone();
    window.global::<ListState>().on_cast(move || {
        s(Command::Start);
    });
    window
        .global::<ListState>()
        .set_commandcode_label(strings::NEW_COMMANDCODE.into());
    let s = send.clone();
    window.global::<ListState>().on_new_commandcode(move || {
        s(Command::NewCommandCode);
    });
    let s = send.clone();
    global.on_start(move || {
        s(Command::Start);
    });
    let selected_command = |build: fn(SessionKey) -> Command| {
        let weak = window.as_weak();
        let sender = send.clone();
        move || {
            if let Some(window) = weak.upgrade()
                && let Ok(key) =
                    SessionKey::deserialize(window.global::<ConversationState>().get_key().as_str())
            {
                sender(build(key));
            }
        }
    };
    global.on_resume(selected_command(|key| Command::Resume {
        key,
        from_list: false,
    }));
    let s = send.clone();
    window.global::<ListState>().on_resume(move |key| {
        if let Ok(key) = SessionKey::deserialize(key.as_str()) {
            s(Command::Resume {
                key,
                from_list: true,
            });
        }
    });
    global.on_dismiss(selected_command(|key| Command::Dismiss {
        key,
        from_list: false,
    }));
    let s = send.clone();
    window.global::<ListState>().on_dismiss(move |key| {
        if let Ok(key) = SessionKey::deserialize(key.as_str()) {
            s(Command::Dismiss {
                key,
                from_list: true,
            });
        }
    });
    let s = send.clone();
    global.on_choose(move |id| {
        s(Command::Choose(id.into()));
    });
    let weak = window.as_weak();
    let s = send.clone();
    global.on_confirm(move || {
        if let Some(window) = weak.upgrade()
            && let Ok(key) = SessionKey::deserialize(
                window
                    .global::<ListState>()
                    .get_cast_confirmation_key()
                    .as_str(),
            )
        {
            s(Command::Confirm(key));
        }
    });
    global.on_close(move || {
        send(Command::Close);
    });
    let (visible, mut visibility) = watch::channel(true);
    global.on_app_visibility(move |value| {
        visible.send_replace(value);
    });
    let weak = window.as_weak();
    crate::window_state::on_visibility(move |value| {
        if let Some(window) = weak.upgrade() {
            window.global::<CastState>().invoke_app_visibility(value);
        }
    });
    let mut snapshots = context.snapshots.subscribe();
    let weak = window.as_weak();
    let commands = context.commands.clone();
    context.runtime.spawn(async move {
        let mut snapshot: Option<Arc<AppSnapshot>> = None; let mut state = State::default(); let mut dialog = Dialog::default(); let mut origin = String::new();
        // Conta Command Code no servidor: decide se o segundo FAB aparece.
        let mut commandcode = false;
        let mut next_poll = tokio::time::Instant::now();
        let mut loaded = false;
        let mut resume_runtimes = std::collections::HashMap::<String, ResumeRuntime>::new();
        let mut next_resume_retry: Option<tokio::time::Instant> = None;
        let mut published_resumable = Vec::new();
        // Contato recém-chamado: a conversa dele abre sozinha quando ele entra no escritório.
        let mut follow: Option<String> = None;
        loop {
            let mut refresh = false;
            tokio::select! {
                biased;
                value = snapshots.recv() => {
                    let value = match value { Ok(value) => value, Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue, Err(_) => break };
                    let next_origin = dialog.target.as_ref().filter(|_| dialog.from_list).map(|s| s.key.origin.as_str()).or_else(|| value.selected.as_ref().map(|s| s.key.origin.as_str())).or(value.filter.as_deref()).or_else(|| value.servers.first().map(|s| s.api.origin())).unwrap_or_default();
                    if next_origin != origin { origin = next_origin.into(); state = State::default(); dialog = Dialog::default(); refresh = true; loaded = false; follow = None; commandcode = false; }
                    if value.servers.iter().find(|s| s.api.origin() == origin).is_some_and(|s| !s.needs_login && s.reading.connection == "connected")
                        && snapshot.as_ref().and_then(|old| old.servers.iter().find(|s| s.api.origin() == origin)).is_none_or(|s| s.needs_login || s.reading.connection != "connected")
                    {
                        refresh = true;
                    }
                    if snapshot.as_ref().and_then(|s| s.selected.as_ref()).map(|s| &s.key) != value.selected.as_ref().map(|s| &s.key) {
                        if !state.pending_submission { state.result.clear(); }
                        if !dialog.from_list { dialog = Dialog::default(); }
                    }
                    if dialog.target.is_some()
                        && (snapshot.as_ref().is_some_and(|old| old.filter != value.filter)
                            || dialog.current_target(&value, &origin).is_none())
                    {
                        dialog = Dialog::default();
                    }
                    snapshot = Some(value);
                }
                changed = visibility.changed() => { if changed.is_err() { break; } refresh = *visibility.borrow(); }
                _ = tokio::time::sleep_until(next_resume_retry.unwrap_or(next_poll)), if next_resume_retry.is_some() => {}
                _ = tokio::time::sleep_until(next_poll), if !origin.is_empty() && *visibility.borrow() && state.should_poll() => { refresh = true; }
                command = receive.recv() => {
                    let Some((command, _guard)) = command else { break };
                    let Some(snap) = &snapshot else { continue };
                    if let Command::Resume { key, from_list: true } = &command
                        && key.origin != origin
                    {
                        origin = key.origin.clone(); state = State::default(); dialog = Dialog::default(); loaded = false; follow = None; commandcode = false;
                    }
                    let Some(server) = snap.servers.iter().find(|s| s.api.origin() == origin) else { continue };
                    let selected = snap.selected.as_ref();
                    if !matches!(command, Command::Close)
                        && (server.needs_login || server.reading.connection != "connected"
                            || (state.availability != "available" && !matches!(command, Command::Resume { from_list: true, .. })))
                    {
                        continue;
                    }
                    match command {
                        // No desktop a lista fica ao lado da conversa: chamar um personagem não depende de seleção.
                        request @ (Command::Start | Command::NewCommandCode | Command::Resume { .. }) => {
                            if dialog.choice.is_some() || dialog.target.is_some()
                                || (matches!(request, Command::NewCommandCode) && !commandcode)
                            {
                                continue;
                            }
                            if let Err(error) = state.refresh(&server.api, true).await {
                                unauthorized(&commands, &origin, &error); continue;
                            }
                            if state.availability != "available" { continue; }
                            let target = if let Command::Resume { key, from_list } = &request {
                                let target = if *from_list { list_target(snap, &origin, key) } else { selected.filter(|s| &s.key == key) };
                                let Some(target) = target.filter(|s| state.can_resume(s)) else { continue };
                                Some(target)
                            } else {
                                None
                            };
                            let choice = state.free(&server.reading.sessions, target);
                            if request.picks_model(&state, choice) {
                                dialog.choice = choice.cloned();
                            } else {
                                let id = choice.map(|c| c.id.clone());
                                let result = if matches!(request, Command::NewCommandCode) {
                                    state.submit_new_commandcode(&server.api, id.as_deref()).await
                                } else {
                                    state.submit(&server.api, id.as_deref().unwrap_or_default(), target, None, None).await
                                };
                                match result {
                                    Ok(()) if target.is_none() => follow = state.submitted_cast.clone(),
                                    Ok(()) => {}
                                    Err(error) => unauthorized(&commands, &origin, &error),
                                }
                                refresh = true;
                            }
                        }
                        Command::Dismiss { key, from_list } => {
                            if let Err(error) = state.refresh(&server.api, false).await {
                                unauthorized(&commands, &origin, &error); continue;
                            }
                            if state.availability != "available" { continue; }
                            let target = if from_list { list_target(snap, &origin, &key) } else { selected.filter(|s| s.key == key) };
                            if let Some(target) = target.filter(|s| dismissible(&state, s)) {
                                dialog = Dialog { target: Some(target.clone()), from_list, ..Dialog::default() };
                            }
                        }
                        Command::Close => { dialog = Dialog::default(); }
                        Command::Choose(id) => {
                            if state.picks_model()
                                && state.catalog.models.iter().any(|m| m.alias == id)
                                && let Some(choice) = dialog.choice.take()
                            {
                                match state.submit(&server.api, &choice.id, None, None, Some(&id)).await { Ok(()) => follow = state.submitted_cast.clone(), Err(error) => unauthorized(&commands, &origin, &error) }
                                refresh = true;
                            }
                        }
                        Command::Confirm(key) if dialog.target.is_some() => {
                            if let Some(current) = dialog.current_target(snap, &origin).filter(|s| s.key == key && dismissible(&state, s))
                                && let Some(id) = current.agent_id.as_deref()
                                && let Err(error) = state.submit(&server.api, "", None, Some(id), None).await
                            {
                                unauthorized(&commands, &origin, &error);
                            }
                            dialog = Dialog::default(); refresh = true;
                        }
                        _ => {}
                    }
                }
            }
            next_resume_retry = None;
            if let Some(snap) = &snapshot {
                let mut resumable_keys = Vec::new();
                if snap.recent && *visibility.borrow() {
                    for server in &snap.servers {
                        let host = server.api.origin();
                        if server.needs_login || server.reading.connection != "connected" || !server.reading.terminal_allowed {
                            resume_runtimes.remove(host);
                            continue;
                        }
                        if snap.filter.as_deref().is_some_and(|filter| filter != host) {
                            continue;
                        }
                        let candidates = server.reading.sessions.iter().filter(|session| {
                            zaplaud_core::rules::composer::can_resume_cast(session, Some(&session.key.provider))
                        });
                        if candidates.clone().next().is_none() {
                            continue;
                        }
                        let cached = resume_runtimes.get(host);
                        if cached.is_none_or(|value| value.due(tokio::time::Instant::now())) {
                            let result = if host == origin && state.runtime.is_some() {
                                Ok(state.runtime.clone())
                            } else {
                                server.api.cast_catalog().await.map(|catalog| catalog.runtime)
                            };
                            if let Err(error) = &result {
                                unauthorized(&commands, host, error);
                            }
                            resume_runtimes.insert(host.to_owned(), ResumeRuntime::from_result(result, tokio::time::Instant::now()));
                        }
                        match &resume_runtimes[host] {
                            ResumeRuntime::Ready(Some(runtime)) => resumable_keys.extend(candidates
                                .filter(|session| runtime == &session.key.provider)
                                .filter_map(|session| session.key.serialize().ok().map(slint::SharedString::from))),
                            ResumeRuntime::Ready(None) => {}
                            ResumeRuntime::RetryAt(at) => {
                                next_resume_retry = Some(next_resume_retry.map_or(*at, |next| next.min(*at)));
                            }
                        }
                    }
                } else {
                    resume_runtimes.clear();
                }
                if published_resumable != resumable_keys {
                    published_resumable.clone_from(&resumable_keys);
                    update_ui(&weak, move |window| {
                        window.global::<ListState>().set_resumable_keys(ModelRc::new(VecModel::from(resumable_keys)));
                    });
                }
                if let Some(server) = snap.servers.iter().find(|s| s.api.origin() == origin) {
                    if *visibility.borrow() && !server.needs_login && server.reading.connection == "connected" && (server.reading.terminal_allowed || snap.selected.as_ref().is_some_and(|s| s.permission)) {
                        if refresh { if !loaded {
                            // Contas só na carga completa do ciclo existente, sem consulta extra a cada 5 s.
                            match server.api.quotas().await {
                                Ok(accounts) => commandcode = accounts.iter().any(|account| account.provider == "commandcode"),
                                Err(error) => unauthorized(&commands, &origin, &error),
                            }
                        }
                        if let Err(error) = state.refresh(&server.api, !loaded).await { unauthorized(&commands, &origin, &error); } else { loaded = true; } next_poll = tokio::time::Instant::now() + Duration::from_secs(5); }
                    } else { state.availability = "offline".into(); next_poll = tokio::time::Instant::now() + Duration::from_secs(5); }
                    if state.result == "failed" { follow = None; }
                    if let Some(item) = follow.as_deref().and_then(|id| server.reading.sessions.iter().find(|s| s.cast.as_deref() == Some(id) && s.agent_id.is_some() && !s.sub)) {
                        let _ = commands.send(Event::Open(item.key.serialize().unwrap_or_default()));
                        follow = None;
                    }
                    publish(&weak, snap.clone(), state.clone(), &dialog, &origin, commandcode);
                } else { update_ui(&weak, |window| { let list = window.global::<ListState>(); list.set_cast_visible(false); list.set_commandcode_visible(false); list.set_dismissible_keys(ModelRc::default()); list.set_cast_confirmation_key("".into()); let global = window.global::<CastState>(); global.set_resume_visible(false); global.set_dismiss_visible(false); global.set_visible(false); global.set_confirming(false); global.set_status("".into()); }); }
            }
        }
    });
}
fn unauthorized(commands: &mpsc::UnboundedSender<Event>, origin: &str, error: &Error) {
    if matches!(
        error,
        Error::Unauthorized | Error::SessionEnded | Error::Api { status: 401, .. }
    ) {
        let _ = commands.send(Event::Unauthorized(origin.into()));
    }
}
fn status_text(value: &str) -> &'static str {
    match value {
        "pending" => strings::CAST_PENDING,
        "done" => strings::CAST_DONE,
        "busy" => strings::CAST_BUSY,
        "forbidden" => strings::CAST_FORBIDDEN,
        "failed" => strings::CAST_FAILED,
        "unavailable" => strings::CAST_UNAVAILABLE,
        "unknown" => strings::CAST_UNKNOWN,
        _ => "",
    }
}
fn feedback(state: &State, active: bool) -> (&'static str, String) {
    let availability = status_text(&state.availability);
    let result = state.result.as_str();
    let message = if !state.result_detail.is_empty()
        && matches!(result, "busy" | "failed" | "forbidden")
    {
        state.result_detail.as_str()
    } else {
        status_text(result)
    };
    if !availability.is_empty() {
        let mut text = availability.to_owned();
        if !message.is_empty() && message != availability {
            text.push('\n');
            text.push_str(message);
        }
        return ("error", text);
    }
    if message.is_empty() && active {
        return ("pending", strings::CAST_PENDING.to_owned());
    }
    let kind = match result {
        "pending" => "pending",
        "done" => "done",
        "unknown" => "unknown",
        _ => "error",
    };
    (kind, message.to_owned())
}

fn publish(
    weak: &slint::Weak<AppWindow>,
    snapshot: Arc<AppSnapshot>,
    state: State,
    dialog: &Dialog,
    origin: &str,
    commandcode: bool,
) {
    let selected = snapshot.selected.as_ref();
    let server = snapshot.servers.iter().find(|s| s.api.origin() == origin);
    let visible = dialog.choice.is_some();
    let default_model = dialog
        .choice
        .as_ref()
        .and_then(|choice| state.default_model(choice));
    let rows: Vec<_> = if visible {
        state
            .catalog
            .models
            .iter()
            .map(|model| {
                (
                    model.alias.clone(),
                    model.model.clone(),
                    default_model == Some(model.alias.as_str()),
                )
            })
            .collect()
    } else {
        Vec::new()
    };
    let confirming = dialog.target.is_some();
    let title = if confirming { strings::CAST_DISMISS } else { strings::ROLE_PICK_MODEL };
    let warning = if confirming {
        dialog.target.as_ref().map_or_else(
            || strings::CAST_DISMISS_CONFIRM.to_owned(),
            |target| {
                format!(
                    "{}\n{}",
                    target.character_name.as_deref().unwrap_or(&target.title),
                    strings::CAST_DISMISS_CONFIRM
                )
            },
        )
    } else {
        String::new()
    };
    let confirmation_key = dialog
        .target
        .as_ref()
        .and_then(|target| target.key.serialize().ok())
        .unwrap_or_default();
    let dismissible_keys: Vec<slint::SharedString> = server
        .filter(|_| state.availability == "available")
        .into_iter()
        .flat_map(|server| &server.reading.sessions)
        .filter(|session| dismissible(&state, session))
        .filter_map(|session| session.key.serialize().ok().map(Into::into))
        .collect();
    let active = state.availability == "available"
        && selected
            .and_then(|s| s.cast.as_ref())
            .is_some_and(|id| state.active_job(id));
    let (kind, status) = feedback(&state, active);
    update_ui(weak, move |window| {
        let global = window.global::<CastState>();
        let available = state.availability == "available";
        let list = window.global::<ListState>();
        list.set_cast_visible(available);
        list.set_commandcode_visible(available && commandcode);
        list.set_dismissible_keys(ModelRc::new(VecModel::from(dismissible_keys)));
        list.set_cast_confirmation_key(confirmation_key.into());
        global.set_resume_visible(
            available
                && snapshot
                    .selected
                    .as_ref()
                    .is_some_and(|s| state.can_resume(s)),
        );
        global.set_dismiss_visible(
            available
                && snapshot
                    .selected
                    .as_ref()
                    .is_some_and(|s| state.can_dismiss(s)),
        );
        global.set_enabled(!state.sending);
        global.set_dismiss_enabled(
            !state.sending
                && !snapshot
                    .selected
                    .as_ref()
                    .and_then(|s| s.cast.as_ref())
                    .is_some_and(|id| state.active_job(id)),
        );
        global.set_status(status.into());
        global.set_status_kind(kind.into());
        global.set_visible(visible);
        global.set_confirming(confirming);
        global.set_title(title.into());
        global.set_warning(warning.into());
        global.set_rows(ModelRc::new(VecModel::from(
            rows.into_iter()
                .map(|(id, name, selected)| CastRow {
                    id: id.into(),
                    selected,
                    name: name.into(),
                })
                .collect::<Vec<_>>(),
        )));
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use zaplaud_core::model::CastCatalog;

    #[test]
    fn active_job_does_not_repeat_pending_or_hide_a_rejection() {
        let mut state = State::default();
        state.availability = "available".into();
        state.result = "pending".into();
        assert_eq!(feedback(&state, true), ("pending", strings::CAST_PENDING.into()));
        state.result = "busy".into();
        state.result_detail = "Servidor ocupado".into();
        assert_eq!(feedback(&state, true), ("error", state.result_detail.clone()));
    }

    #[test]
    fn transient_catalog_error_retries_but_success_without_runtime_does_not() {
        let now = tokio::time::Instant::now();
        let failed = ResumeRuntime::from_result(
            Err(Error::Api {
                status: 503,
                retry_after: None,
                code: None,
                attachments_expired: false,
                detail: String::new(),
            }),
            now,
        );
        let retry_at = failed.retry_at().expect("falha transitória deve reagendar");
        assert_eq!(retry_at.duration_since(now), Duration::from_secs(15));
        assert!(!failed.due(retry_at - Duration::from_millis(1)));
        assert!(failed.due(retry_at));
        let recovered = ResumeRuntime::from_result(Ok(Some("omp".into())), retry_at);
        assert!(matches!(recovered, ResumeRuntime::Ready(Some(runtime)) if runtime == "omp"));
        assert_eq!(
            ResumeRuntime::from_result(Ok(None), retry_at).retry_at(),
            None
        );
    }

    #[test]
    fn list_dismisses_only_open_cast_or_new_main_sessions_without_jobs() {
        let mut state = State {
            characters: vec![CastChoice {
                id: "contact".into(),
                name: "Contact".into(),
                avatar: None,
                model: None,
            }],
            ..State::default()
        };
        let mut item = SessionItem {
            agent_id: Some("live".into()),
            cast_opened: true,
            cast: Some("contact".into()),
            ..SessionItem::default()
        };
        assert!(dismissible(&state, &item));
        for status in ["queued", "sent", "waiting"] {
            state.jobs.jobs.insert("contact".into(), status.into());
            assert!(!dismissible(&state, &item));
        }
        state.jobs.jobs.insert("contact".into(), "done".into());
        assert!(dismissible(&state, &item));
        item.cast = Some("unlisted".into());
        assert!(!dismissible(&state, &item));
        item.cast = Some("novo-1".into());
        assert!(dismissible(&state, &item));
        item.sub = true;
        assert!(!dismissible(&state, &item));
        item.sub = false;
        item.cast_opened = false;
        assert!(!dismissible(&state, &item));
        item.cast_opened = true;
        item.agent_id = None;
        assert!(!dismissible(&state, &item));
    }

    #[test]
    fn list_confirmation_keeps_its_row_without_selecting_it() {
        use crate::feature::ServerSnapshot;
        use zaplaud_core::{api::HabblaudApi, model::ReadingState};

        let origin = "https://example.com";
        let mut item = SessionItem {
            agent_id: Some("original-agent".into()),
            ..SessionItem::default()
        };
        item.key.origin = origin.into();
        let mut selected = item.clone();
        selected.key.session_id = "another-session".into();
        let mut snapshot = AppSnapshot {
            selected: Some(selected),
            filter: None,
            recent: false,
            servers: vec![ServerSnapshot {
                api: HabblaudApi::new(origin).unwrap(),
                reading: ReadingState {
                    sessions: vec![item.clone()],
                    ..ReadingState::default()
                },
                needs_login: false,
            }],
        };
        let dialog = Dialog {
            target: Some(item),
            from_list: true,
            ..Dialog::default()
        };
        assert!(dialog.current_target(&snapshot, origin).is_some());
        assert!(
            dialog
                .current_target(&snapshot, "https://other.test")
                .is_none()
        );
        snapshot.servers[0].reading.sessions[0].agent_id = Some("replacement".into());
        assert!(dialog.current_target(&snapshot, origin).is_none());
        snapshot.servers[0].reading.sessions.clear();
        assert!(dialog.current_target(&snapshot, origin).is_none());
    }

    #[test]
    fn model_step_only_for_new_zeroclaw_with_a_free_character() {
        let mut state = State {
            runtime: Some("zeroclaw".into()),
            catalog: CastCatalog::parse(&serde_json::json!({
                "provider": "zeroclaw",
                "defaultModel": "m_default",
                "models": [
                    {"alias": "m_default", "model": "provider/default"},
                    {"alias": "m_other", "model": "provider/other"}
                ]
            })),
            ..State::default()
        };
        let mut dialog = Dialog {
            ..Dialog::default()
        };
        assert!(!Command::Start.picks_model(&state, None));
        dialog.choice = Some(CastChoice {
            id: "contact".into(),
            name: "Contact".into(),
            avatar: None,
            model: Some("provider/other".into()),
        });
        assert!(Command::Start.picks_model(&state, dialog.choice.as_ref()));
        assert_eq!(
            state.default_model(dialog.choice.as_ref().unwrap()),
            Some("m_other")
        );
        dialog.choice.as_mut().unwrap().model = Some("m_other".into());
        assert_eq!(
            state.default_model(dialog.choice.as_ref().unwrap()),
            Some("m_other")
        );
        dialog.choice.as_mut().unwrap().model = Some("unknown".into());
        assert_eq!(
            state.default_model(dialog.choice.as_ref().unwrap()),
            Some("m_default")
        );
        dialog.choice.as_mut().unwrap().model = None;
        assert_eq!(
            state.default_model(dialog.choice.as_ref().unwrap()),
            Some("m_default")
        );
        let resume = Command::Resume { key: SessionItem::default().key, from_list: true };
        assert!(!resume.picks_model(&state, dialog.choice.as_ref()));
        state.runtime = Some("omp".into());
        assert!(!Command::Start.picks_model(&state, dialog.choice.as_ref()));
        state.runtime = Some("zeroclaw".into());
        state.catalog.models.truncate(1);
        assert!(!Command::Start.picks_model(&state, dialog.choice.as_ref()));
        state.catalog.models.clear();
        assert!(!Command::Start.picks_model(&state, dialog.choice.as_ref()));
    }

    #[test]
    fn duplicate_launch_is_rejected_until_the_first_finishes() {
        let pending = Arc::new(AtomicBool::new(false));
        let first = LaunchGuard::acquire(&pending).unwrap();
        assert!(LaunchGuard::acquire(&pending).is_none());
        drop(first);
        assert!(LaunchGuard::acquire(&pending).is_some());
    }

    #[test]
    fn commandcode_skips_the_configured_zeroclaw_model_picker() {
        let state = State {
            runtime: Some("zeroclaw".into()),
            catalog: CastCatalog::parse(&serde_json::json!({
                "provider": "zeroclaw",
                "models": [
                    {"alias": "m_default", "model": "provider/default"},
                    {"alias": "m_other", "model": "provider/other"}
                ]
            })),
            ..State::default()
        };
        let dialog = Dialog {
            choice: Some(CastChoice {
                id: "contact".into(),
                name: "Contact".into(),
                avatar: None,
                model: Some("provider/other".into()),
            }),
            ..Dialog::default()
        };
        assert!(state.picks_model());
        assert!(!Command::NewCommandCode.picks_model(&state, dialog.choice.as_ref()));
    }
}
