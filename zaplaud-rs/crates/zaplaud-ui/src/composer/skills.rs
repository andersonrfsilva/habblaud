use super::{Action, AppSnapshot, AppWindow, ComposerState, LocalStateStore, strings, update_ui};
use crate::SkillRow;
use slint::{ComponentHandle, Model, ModelRc, SharedString, VecModel};
use tokio::{sync::mpsc::UnboundedSender, task::JoinHandle};
use zaplaud_core::{
    Error,
    api::{HabblaudApi, Skill, SkillCatalog, valid_skill_name},
    model::{MessageDraft, ReadingState, SessionKey},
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

fn split_draft(mut text: &str, omp: bool) -> (Vec<SharedString>, &str) {
    let mut names = Vec::new();
    if omp {
        while let Some((name, rest)) = text.strip_prefix("Use skill://").and_then(|s| s.split_once('\n')) {
            if !valid_skill_name(name) || names.iter().any(|n: &SharedString| n == name) { break; }
            names.push(name.into());
            text = rest;
        }
    }
    (names, text)
}

pub(super) fn restore(global: &ComposerState<'_>, text: &str, omp: bool) {
    let (names, body) = split_draft(text, omp);
    global.set_skill_prefix(text[..text.len() - body.len()].into());
    global.set_selected_skills(ModelRc::new(VecModel::from(names)));
    global.set_text(body.into());
}

pub(super) fn canonical(global: &ComposerState<'_>, body: &str) -> String {
    let mut text = String::from(global.get_skill_prefix());
    text.push_str(body);
    text
}

fn command(text: &str, cursor: i32) -> Option<&str> {
    let before = text.get(..cursor as usize)?;
    if text[cursor as usize..].starts_with(|ch: char| !ch.is_whitespace()) { return None; }
    let token = before.rsplit(char::is_whitespace).next()?;
    let query = token.strip_prefix('/')?;
    (!query.starts_with(['.', '~']) && !query.contains(['/', '\\'])).then_some(query)
}

fn candidate(text: &str) -> Option<&str> {
    let name = text.strip_prefix('/')?.split(char::is_whitespace).next()?;
    (!name.is_empty() && !name.starts_with('/') && !name.contains('\\')).then_some(name)
}

fn slash(draft: &MessageDraft, commands: &[Skill]) -> Result<bool, &'static str> {
    let text = &draft.text;
    let (_, body) = split_draft(text, true);
    let Some(name) = candidate(body) else { return Ok(false); };
    if !commands.iter().any(|entry| entry.name == name) { return Ok(false); }
    if body.len() != text.len() || !draft.attachments.is_empty()
        || text.contains(char::is_control) || text.contains(['\u{2028}', '\u{2029}'])
        || utf16_len(text) > 20_000
    {
        return Err(strings::SLASH_INVALID);
    }
    Ok(true)
}

fn complete(name: &str, body: &str, cursor: i32) -> Option<Result<(String, i32), usize>> {
    let query = command(body, cursor)?;
    if cursor as usize != query.len() + 1 { return None; }
    let rest = &body[cursor as usize..];
    let text = format!("/{name} {}", rest.strip_prefix(' ').unwrap_or(rest));
    let len = utf16_len(&text);
    Some(if len > 20_000 { Err(len) } else { Ok((text, name.len() as i32 + 2)) })
}

pub(super) fn filter(global: &ComposerState<'_>, text: &str, cursor: i32) {
    if !global.get_skills_enabled() || global.get_loading() || global.get_sending() { return; }
    let Some(query) = command(text, cursor) else {
        global.invoke_skills_dismiss();
        return;
    };
    global.set_skill_cursor(cursor);
    global.set_skills_limit("".into());
    global.set_skill_index(0);
    global.set_skill_query(query.into());
    global.set_skill_rows(ModelRc::default());
    global.invoke_skills_filter(query.into());
}

fn insert(prefix: &str, name: &str, body: &str, cursor: i32) -> Option<Result<(String, i32), usize>> {
    let query = command(body, cursor)?;
    let start = cursor as usize - query.len() - 1;
    let rest = &body[cursor as usize..];
    let mut text = prefix.to_owned();
    if !prefix.lines().any(|line| line.strip_prefix("Use skill://") == Some(name)) {
        text.push_str(&format!("Use skill://{name}\n"));
    }
    text.push_str(&body[..start]);
    text.push_str(rest);
    let len = utf16_len(&text);
    Some(if len > 20_000 { Err(len) } else { Ok((text, start as i32)) })
}

pub(super) enum Input {
    Open(String, String),
    Close,
    Retry,
    Filter(String),
    Toggle(String),
    Remember(SessionKey, String),
    Loaded(u64, Result<(SkillCatalog, SkillHistory), Error>),
}

pub(super) fn bind(window: &AppWindow, global: &ComposerState<'_>, actions: &UnboundedSender<Action>) {
    global.set_skills_title(strings::SKILLS_TITLE.into());
    global.set_skills_empty(strings::SKILLS_EMPTY.into());
    global.set_skills_error_label(strings::SKILLS_ERROR.into());
    global.set_skills_retry_label(strings::SKILLS_RETRY.into());
    global.set_skills_favorite_label(strings::SKILLS_FAVORITE.into());
    global.set_skills_unfavorite_label(strings::SKILLS_UNFAVORITE.into());
    let tx = actions.clone();
    let weak = window.as_weak();
    global.on_skills_filter(move |query| {
        let Some(window) = weak.upgrade() else { return; };
        let global = window.global::<ComposerState>();
        if global.get_skills_open() {
            let _ = tx.send(Action::Skills(Input::Filter(query.into())));
        } else if tx.send(Action::Skills(Input::Open(global.get_draft_key().into(), query.into()))).is_ok() {
            global.set_skills_loading(true);
            global.set_skills_error(false);
            global.set_skills_limit("".into());
            global.set_skill_rows(ModelRc::default());
            global.set_skills_open(true);
        }
    });
    let tx = actions.clone();
    let weak = window.as_weak();
    global.on_skills_dismiss(move || {
        let Some(window) = weak.upgrade() else { return; };
        let global = window.global::<ComposerState>();
        if global.get_skills_open() {
            global.set_skills_open(false);
            let _ = tx.send(Action::Skills(Input::Close));
        }
    });
    let tx = actions.clone();
    global.on_skills_retry(move || { let _ = tx.send(Action::Skills(Input::Retry)); });
    let tx = actions.clone();
    global.on_skills_toggle(move |name| { let _ = tx.send(Action::Skills(Input::Toggle(name.into()))); });
    let tx = actions.clone();
    let weak = window.as_weak();
    global.on_skills_pick(move |index| {
        let window = weak.unwrap();
        let global = window.global::<ComposerState>();
        let cursor = global.get_skill_cursor();
        if !global.get_skills_open() || global.get_sending() || global.get_loading() { return cursor; }
        let Some(row) = global.get_skill_rows().row_data(index as usize) else { return cursor; };
        let result = if row.is_command {
            if !global.get_skill_prefix().is_empty() || global.get_attachments().row_count() != 0 {
                global.set_skills_limit(strings::SLASH_INVALID.into());
                return cursor;
            }
            complete(&row.name, &global.get_text(), cursor)
        } else {
            insert(&global.get_skill_prefix(), &row.name, &global.get_text(), cursor)
        };
        let Some(result) = result else { return cursor; };
        match result {
            Err(len) => {
                global.set_skills_limit(format!("{len}/20000").into());
                cursor
            }
            Ok((text, offset)) => {
                global.invoke_skills_dismiss();
                restore(&global, &text, true);
                global.set_input_revision(global.get_input_revision().wrapping_add(1));
                global.invoke_edited(global.get_text(), -1);
                if !row.is_command && let Ok(key) = SessionKey::deserialize(&global.get_draft_key()) {
                    let _ = tx.send(Action::Skills(Input::Remember(key, row.name.into())));
                }
                offset
            }
        }
    });
    let weak = window.as_weak();
    global.on_skills_remove(move |name| {
        let window = weak.unwrap();
        let global = window.global::<ComposerState>();
        let prefix = global.get_skill_prefix().replace(&format!("Use skill://{name}\n"), "");
        restore(&global, &(prefix + global.get_text().as_str()), true);
        global.set_input_revision(global.get_input_revision().wrapping_add(1));
        global.invoke_edited(global.get_text(), -1);
    });
}

#[derive(Default)]
pub(super) struct Picker {
    context: Option<(Target, HabblaudApi)>,
    open: bool,
    query: String,
    catalog: Option<SkillCatalog>,
    failed: bool,
    notice: Option<Result<bool, &'static str>>,
    history: SkillHistory,
    generation: u64,
    request: Option<JoinHandle<()>>,
}

impl Picker {
    pub(super) fn sync(&mut self, weak: &slint::Weak<AppWindow>, snapshot: &AppSnapshot) -> bool {
        let next = context(snapshot);
        if next.as_ref().map(|(t, _)| t) == self.context.as_ref().map(|(t, _)| t) {
            return false;
        }
        self.close();
        self.catalog = None;
        self.notice = None;
        self.failed = false;
        let enabled = next.is_some();
        self.context = next;
        update_ui(weak, move |w| {
            let global = w.global::<ComposerState>();
            global.set_skills_open(false);
            global.set_skills_enabled(enabled);
            global.set_slash_notice("".into());
            global.set_slash_blocked(false);
            global.set_skill_rows(ModelRc::default());
        });
        enabled
    }

    fn close(&mut self) {
        self.generation = self.generation.wrapping_add(1);
        if let Some(job) = self.request.take() { job.abort(); }
        self.open = false;
        self.query.clear();
    }

    fn accepts(&self, generation: u64) -> bool {
        (self.open || self.request.is_some()) && self.generation == generation
    }

    fn publish_rows(&self, weak: &slint::Weak<AppWindow>) {
        if !self.open { return; }
        let Some(catalog) = &self.catalog else { return; };
        let skills = rows(&catalog.skills, &self.history, &self.query);
        let commands = command_rows(&catalog.commands, &self.query);
        let query = self.query.clone();
        update_ui(weak, move |w| {
            let global = w.global::<ComposerState>();
            if global.get_skills_open() && global.get_skill_query() == query {
                let mut rows = skills;
                if global.get_skill_cursor() as usize == query.len() + 1
                    && global.get_skill_prefix().is_empty() && global.get_attachments().row_count() == 0
                {
                    rows.extend(commands);
                    if let Some(index) = rows.iter().position(|row| row.is_command && row.name.as_str() == query) {
                        rows[..=index].rotate_right(1);
                    }
                }
                global.set_skill_index(0);
                global.set_skill_rows(ModelRc::new(VecModel::from(rows)));
            }
        });
    }

    fn load(&mut self, weak: &slint::Weak<AppWindow>, tx: &UnboundedSender<Action>, store: &LocalStateStore) {
        let Some((target, api)) = self.context.clone() else { return; };
        if let Some(job) = self.request.take() { job.abort(); }
        self.catalog = None;
        self.failed = false;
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

    fn classify(&self, key: &SessionKey, draft: &MessageDraft) -> Result<bool, &'static str> {
        if !self.context.as_ref().is_some_and(|(target, _)| &target.key == key)
            || !(draft.text.starts_with('/') || draft.text.starts_with("Use skill://"))
        {
            return Ok(false);
        }
        match &self.catalog {
            Some(catalog) => slash(draft, &catalog.commands),
            None if candidate(split_draft(&draft.text, true).1).is_none() => Ok(false),
            None if self.failed => Err(strings::SKILLS_ERROR),
            None => Err(""),
        }
    }

    pub(super) fn inspect(&mut self, state: &super::State, weak: &slint::Weak<AppWindow>, tx: &UnboundedSender<Action>, store: &LocalStateStore) {
        let Some(key) = state.composer.key.as_ref() else { return; };
        let result = self.classify(key, &state.composer.draft);
        if result == Err("") && self.request.is_none() {
            self.load(weak, tx, store);
        }
        if self.notice == Some(result) { return; }
        self.notice = Some(result);
        update_ui(weak, move |w| {
            let global = w.global::<ComposerState>();
            global.set_slash_blocked(result.is_err());
            global.set_slash_notice(match result {
                Ok(true) => strings::SLASH_HINT,
                Ok(false) => "",
                Err(message) => message,
            }.into());
        });
    }

    pub(super) fn send(&self, key: &SessionKey, draft: &MessageDraft, agent_id: String, confirmed: bool, eligible: bool) -> Option<super::Event> {
        Some(if self.classify(key, draft).ok()? {
            super::Event::Slash { agent_id, confirmed, eligible, text: draft.text.clone() }
        } else {
            super::Event::Send { agent_id, confirmed, eligible }
        })
    }

    pub(super) async fn handle(&mut self, input: Input, weak: &slint::Weak<AppWindow>, tx: &UnboundedSender<Action>, store: &LocalStateStore, available: bool) {
        match input {
            Input::Close => self.close(),
            Input::Remember(key, name) => {
                let store = store.clone();
                let _ = tokio::task::spawn_blocking(move || store.update_skill_history(&key, |h| h.select(name))).await;
            }
            Input::Open(key, query) if available && !self.open && self.context.as_ref().is_some_and(|(t, _)| SessionKey::deserialize(&key).ok().as_ref() == Some(&t.key)) => {
                self.open = true;
                self.query = query;
                if self.request.is_none() { self.load(weak, tx, store); }
            }
            Input::Open(..) if !self.open => update_ui(weak, |w| {
                let global = w.global::<ComposerState>();
                global.set_skills_open(false);
            }),
            Input::Retry if self.request.is_none() => self.load(weak, tx, store),
            Input::Filter(query) if self.open => {
                self.query = query;
                self.publish_rows(weak);
            }
            Input::Loaded(generation, result) if self.accepts(generation) => {
                self.request = None;
                match result {
                    Ok((catalog, history)) => {
                        self.catalog = Some(catalog);
                        self.history = history;
                        self.publish_rows(weak);
                        update_ui(weak, |w| w.global::<ComposerState>().set_skills_loading(false));
                    }
                    Err(error) => {
                        self.failed = true;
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
            Input::Toggle(name) if self.open && self.catalog.as_ref().is_some_and(|c| c.skills.iter().any(|s| s.name == name)) => {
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
                .filter(|name| !history.favorites.contains(name))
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
            label: strings::SKILL_ROW.replace("%1$s", &skill.name).into(),
            is_command: false,
            description: skill.description.as_deref().unwrap_or("").into(),
            section: section.into(),
            favorite: history.favorites.contains(&skill.name),
        })
    }).collect()
}

fn command_rows(commands: &[Skill], query: &str) -> Vec<SkillRow> {
    let query = query.trim().to_lowercase();
    commands.iter().filter(|entry| {
        query.is_empty() || entry.name.to_lowercase().contains(&query)
            || entry.description.as_ref().is_some_and(|d| d.to_lowercase().contains(&query))
    }).map(|entry| SkillRow {
        name: entry.name.as_str().into(),
        label: strings::COMMAND_ROW.replace("%1$s", &entry.name).into(),
        description: entry.description.as_deref().unwrap_or("").into(),
        is_command: true,
        ..Default::default()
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
        let prefix = "Use skill://time/ação\n";
        let body = "revise /im depois 😀";
        let (text, cursor) = insert(prefix, "improve", body, 10).unwrap().unwrap();
        assert_eq!(text, "Use skill://time/ação\nUse skill://improve\nrevise  depois 😀");
        assert_eq!(cursor, 7);
        assert_eq!(split_draft(&text, true).1, "revise  depois 😀");
        assert_eq!(split_draft(&text, false).1, text);
        assert_eq!(insert(prefix, "time/ação", "/", 1).unwrap().unwrap().0, prefix);
        let draft = "😀".repeat((20_000 - 14) / 2);
        assert_eq!(insert("", "a", &format!("/ {draft}"), 1), Some(Err(20_001)));
        assert_eq!(insert("", "a", &format!("/ {draft}x"), 1), Some(Err(20_002)));
        assert_eq!(insert("", "a", &format!("/ {}x", &draft[4..]), 1).unwrap().unwrap().0.encode_utf16().count(), 20_000);
    }

    #[test]
    fn skill_command_requires_token_boundary_and_valid_prefix() {
        for text in ["https://site/im", "dir/im", "//host", "foo /im ", "/tmp\\x", "/tmp/arq", "/.config", "/~user", "/time/"] {
            assert_eq!(command(text, text.len() as i32), None);
        }
        for text in ["Use skill://../a\n", "Use skill://x y\n", "Use skill://a"] {
            assert_eq!(split_draft(text, true).1, text);
        }
        assert_eq!(command("😀 /im", 8), Some("im"));
        assert_eq!(command("/ação", 7), Some("ação"));
        assert_eq!(command("revise /imtexto", 10), None);
        assert_eq!(insert("", "improve", "revise /imtexto", 10), None);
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
            [("outra", strings::SKILLS_FAVORITES, true), ("time/ação", strings::SKILLS_RECENT, false)]);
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
    fn slash_picker_distinguishes_commands_and_preserves_arguments() {
        let entries = [Skill { name: "ext:run".into(), description: Some("Ação".into()) }];
        let commands = command_rows(&entries, "ação");
        let skills = rows(&entries, &SkillHistory::default(), "ação");
        assert!(commands[0].is_command && !skills[0].is_command);
        assert_ne!(commands[0].label, skills[0].label);
        assert_eq!(complete("ext:run", "/ex", 3), Some(Ok(("/ext:run ".into(), 9))));
        assert_eq!(complete("ext:run", "/ex argumento", 3), Some(Ok(("/ext:run argumento".into(), 9))));
        assert_eq!(complete("ext:run", "use /ex", 7), None);
    }

    #[test]
    fn slash_requires_exact_catalog_name_and_an_unmixed_single_line() {
        let entries = [Skill { name: "ext:run".into(), description: None }];
        let check = |text: &str| slash(&MessageDraft { text: text.into(), ..Default::default() }, &entries);
        assert_eq!(check("/ext:run"), Ok(true));
        assert_eq!(check("/ext:run /tmp/a"), Ok(true));
        for text in ["/ext", "/ext:run/file", "/tmp/a", "use /ext:run", " /ext:run", "/EXT:RUN"] {
            assert_eq!(check(text), Ok(false));
        }
        for text in ["/ext:run\nx", "/ext:run \u{1b}", "/ext:run\targ", "Use skill://foo\n/ext:run"] {
            assert_eq!(check(text), Err(strings::SLASH_INVALID));
        }
        assert_eq!(check(&format!("/ext:run {}", "😀".repeat(10_000))), Err(strings::SLASH_INVALID));
    }

    #[test]
    fn skill_picker_cancel_invalidates_late_results_without_editing_draft() {
        let mut picker = Picker::default();
        picker.open = true;
        picker.generation = 7;
        assert!(picker.accepts(7));
        picker.close();
        assert!(!picker.accepts(7));
        picker.open = true;
        assert!(!picker.accepts(7));
    }
}
