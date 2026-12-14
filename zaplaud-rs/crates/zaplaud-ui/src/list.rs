use crate::{
    AppEvents, AppWindow, AvatarColors, ConversationState, Icons, Labels, ListState, LoginState,
    QuotaRow, ServerRow, SessionRow, Theme, avatars, formatted,
    state::{AppState, Event, now_millis},
    strings, update_ui,
};
use slint::{ComponentHandle, Model, ModelRc, VecModel};
use zaplaud_core::{
    model::{SessionItem, sub_session},
    rules::composer::model_brand,
    rules::list::{
        combined_connection, is_loading, merge_sessions, server_label, visible_sessions,
        weekly_quotas,
    },
};

pub fn setup(window: &AppWindow, context: &crate::feature::FeatureContext) {
    let labels = window.global::<Labels>();
    labels.set_reading_connected(strings::READING_CONNECTED.into());
    labels.set_reading_connecting(strings::READING_CONNECTING.into());
    labels.set_reading_offline(strings::READING_OFFLINE.into());
    labels.set_cast_start(strings::CAST_START.into());
    labels.set_pin_session(strings::PIN_SESSION.into());
    labels.set_unpin_session(strings::UNPIN_SESSION.into());
    labels.set_collapse(strings::COLLAPSE.into());
    labels.set_favorite_session(strings::FAVORITE_SESSION.into());
    labels.set_unfavorite_session(strings::UNFAVORITE_SESSION.into());
    labels.set_favorite_sessions(strings::FAVORITE_SESSIONS.into());
    labels.set_pinned_sessions(strings::PINNED_SESSIONS.into());
    window
        .global::<ListState>()
        .set_quota_title(strings::QUOTA_WEEKLY_TITLE.into());
    window
        .global::<ListState>()
        .on_can_dismiss(|key, keys| keys.iter().any(|candidate| candidate == key));
    let sender = &context.commands;
    let send = sender.clone();
    window.global::<ListState>().on_open(move |key| {
        let _ = send.send(Event::Open(key.into()));
    });
    let send = sender.clone();
    window.global::<ListState>().on_load_more_recent(move || {
        let _ = send.send(Event::LoadMoreRecent);
    });
    let send = sender.clone();
    window.global::<ListState>().on_toggle_pin(move |key| {
        let _ = send.send(Event::ToggleMark {
            key: key.into(),
            pin: true,
        });
    });
    let send = sender.clone();
    window.global::<ListState>().on_toggle_favorite(move |key| {
        let _ = send.send(Event::ToggleMark {
            key: key.into(),
            pin: false,
        });
    });
    let send = sender.clone();
    let weak = window.as_weak();
    window.global::<ListState>().on_changed(move || {
        if let Some(window) = weak.upgrade() {
            let list = window.global::<ListState>();
            let tab = list.get_tab();
            let _ = send.send(Event::Filter {
                origin: list.get_filter().into(),
                query: list.get_query().into(),
                recent: tab != 0,
                favorites: tab == 2,
            });
        }
    });
    let weak = window.as_weak();
    window.global::<ListState>().on_add_server(move || {
        if let Some(window) = weak.upgrade() {
            let login = window.global::<LoginState>();
            login.set_server_url("".into());
            login.set_message("".into());
            login.set_visible(true);
        }
    });
    let weak = window.as_weak();
    window.global::<ListState>().on_relogin(move |origin| {
        if let Some(window) = weak.upgrade() {
            let login = window.global::<LoginState>();
            login.set_server_url(origin);
            login.set_message("".into());
            login.set_visible(true);
        }
    });
    let weak = window.as_weak();
    window.global::<ListState>().on_settings(move || {
        if let Some(window) = weak.upgrade() {
            window.global::<AppEvents>().invoke_settings();
        }
    });
    let send = sender.clone();
    let weak = window.as_weak();
    window.global::<ListState>().on_avatar(move |key| {
        if let Some(window) = weak.upgrade() {
            let model = window.global::<ListState>().get_rows();
            if model
                .iter()
                .any(|row| row.key == key && row.avatar.size().width > 0)
            {
                return;
            }
        }
        let _ = send.send(Event::Avatar(key.into()));
    });
}

/// Personagem, pasta, modelo sem provedor nem fornecedor, nível de raciocínio e, com vários servidores, o servidor.
/// O estado fica na linha de atividade.
pub fn subtitle(item: &SessionItem, multiple: bool) -> String {
    let name = item
        .character_name
        .as_deref()
        .filter(|name| *name != item.title);
    let project = item
        .project
        .as_deref()
        .map(|p| p.rsplit('/').next().unwrap_or(p));
    let model = item
        .model
        .as_deref()
        .filter(|m| !m.is_empty())
        .map(short_model);
    let thinking = item
        .thinking
        .as_deref()
        .filter(|t| !t.is_empty())
        .map(crate::settings::thinking_label);
    [
        name.map(str::to_owned),
        project.map(str::to_owned),
        model,
        thinking,
        multiple.then(|| server_label(&item.key.origin)),
    ]
    .into_iter()
    .flatten()
    .collect::<Vec<_>>()
    .join(" · ")
}
/// "anthropic/claude-opus-5-5" vira "opus-5-5"; mesma lista de fornecedores do `shortModel` do Kotlin.
pub(crate) fn short_model(model: &str) -> String {
    let model = model.rsplit('/').next().unwrap_or(model);
    const VENDORS: [&str; 10] = [
        "claude", "gpt", "gemini", "grok", "glm", "kimi", "qwen", "deepseek", "mistral", "llama",
    ];
    VENDORS
        .iter()
        .find_map(|v| {
            model
                .get(..v.len() + 1)
                .filter(|p| p.eq_ignore_ascii_case(&format!("{v}-")))
                .map(|_| &model[v.len() + 1..])
        })
        .unwrap_or(model)
        .to_owned()
}
fn relative_time(at: i64, now: i64) -> String {
    let value = zaplaud_core::rules::time::relative_time(at, now);
    match value.amount {
        Some(amount) => formatted(&format!("{}_short", value.key), &[&amount.to_string()]),
        None => strings::TIME_NOW.into(),
    }
}
fn last_interaction(item: &SessionItem) -> Option<i64> {
    item.replies.last().copied().max(item.last_at)
}
fn activity(item: &SessionItem, now: i64) -> String {
    if item.agent_id.is_none() || item.status.as_deref() != Some("working") {
        return String::new();
    }
    activity_text(item.activity.as_deref(), item.status_since, now)
}
pub(crate) fn activity_text(activity: Option<&str>, since: Option<i64>, now: i64) -> String {
    let text = zaplaud_core::rules::time::status_line_text(activity)
        .unwrap_or_else(|| strings::STATUS_LINE_WORKING.into());
    match since {
        Some(since) => {
            let timer = zaplaud_core::rules::time::stopwatch(now.saturating_sub(since));
            if text.is_empty() {
                timer
            } else {
                format!("{text}… ({timer})")
            }
        }
        None => format!("{text}…"),
    }
}
#[derive(Clone)]
struct Row {
    item: SessionItem,
    unread: usize,
    selected: bool,
    sub_last: bool,
    subtitle: String,
    activity: String,
    time: String,
    marks: zaplaud_store::SessionMarks,
    /// «Pedido: …» ou «Resposta: …» quando a busca no servidor achou a frase nesta sessão.
    search: String,
}

pub fn publish(state: &AppState, weak: &slint::Weak<AppWindow>) {
    let sessions = merge_sessions(
        state
            .servers
            .iter()
            .map(|s| (s.api.origin(), &s.reading.state)),
        state.filter.as_deref(),
    );
    let sessions = visible_sessions(&sessions, state.recent, &state.query, &state.search_hits);
    let mut marked: Vec<_> = sessions
        .into_iter()
        .map(|item| {
            let marks = item
                .key
                .serialize()
                .ok()
                .map(|serialized| zaplaud_store::storage_hash(&serialized))
                .and_then(|id| {
                    state
                        .servers
                        .iter()
                        .find(|server| server.api.origin() == item.key.origin)
                        .map(|server| server.marks_of(&id))
                })
                .unwrap_or_default();
            (item, marks)
        })
        .collect();
    order_marked_sessions(&mut marked, state.favorites);
    let selected = state
        .servers
        .iter()
        .find_map(|s| s.reading.state.selected.clone());
    let now = now_millis();
    let multiple = state.servers.len() > 1 && state.filter.is_none();
    let mut rows = Vec::new();
    for (item, marks) in marked {
        let unread = state
            .servers
            .iter()
            .find(|s| s.api.origin() == item.key.origin)
            .and_then(|s| s.reading.state.unread.get(&item.key))
            .copied()
            .unwrap_or(0);
        for (session, is_sub, sub_last) in std::iter::once((item.clone(), false, false)).chain(
            item.subagents.iter().enumerate().map(|(index, sub)| {
                let mut session = sub_session(&item, sub);
                if sub.advisor {
                    session.title = formatted("advisor_name", &[&sub.name]);
                }
                (session, true, index + 1 == item.subagents.len())
            }),
        ) {
            rows.push(Row {
                selected: selected.as_ref().is_some_and(|s| s.key == session.key),
                sub_last,
                marks: if is_sub { Default::default() } else { marks },
                search: state
                    .search_hits
                    .get(&session.key)
                    .filter(|_| !is_sub)
                    .map(|hit| {
                        let key = if hit.role == "user" {
                            "search_hit_prompt"
                        } else {
                            "search_hit_reply"
                        };
                        formatted(key, &[&hit.snippet])
                    })
                    .unwrap_or_default(),
                unread: if is_sub { 0 } else { unread },
                subtitle: if is_sub {
                    session.activity.clone().unwrap_or_default()
                } else {
                    subtitle(&session, multiple)
                },
                activity: if is_sub {
                    String::new()
                } else {
                    activity(&session, now)
                },
                time: if session.agent_id.is_none() {
                    last_interaction(&session)
                        .and_then(|at| zaplaud_core::rules::time::platform_recent_time(at, now))
                        .unwrap_or_default()
                } else {
                    session
                        .replies
                        .last()
                        .copied()
                        .or(session.last_at)
                        .map(|at| relative_time(at, now))
                        .unwrap_or_default()
                },
                item: session,
            });
        }
    }
    let servers: Vec<_> = state
        .servers
        .iter()
        .map(|s| {
            (
                s.api.origin().to_owned(),
                s.reading.state.connection.clone(),
                s.reading.needs_login,
                s.reading.state.error.clone(),
            )
        })
        .collect();
    let connection = combined_connection(
        state
            .servers
            .iter()
            .map(|s| (&s.reading.state, s.reading.needs_login)),
    )
    .to_owned();
    let can_cancel = !servers.is_empty();
    let loading = state
        .servers
        .iter()
        .any(|s| is_loading(&s.reading.state, s.reading.needs_login));
    let terminal_allowed = state
        .servers
        .iter()
        .any(|s| s.reading.state.terminal_allowed);
    let server_notices = servers
        .iter()
        .any(|(_, _, needs_login, error)| *needs_login || error.is_some());
    let quotas: Vec<_> = weekly_quotas(
        state
            .servers
            .iter()
            .flat_map(|s| &s.reading.repository.accounts),
    )
    .into_iter()
    .map(|quota| QuotaRow {
        label: quota.label.into(),
        percent: format!("{}%", quota.utilization.round() as i64).into(),
        fraction: (quota.utilization / 100.0).clamp(0.0, 1.0) as f32,
        severity: if quota.exhausted || quota.utilization >= 90.0 {
            2
        } else if quota.utilization >= 70.0 {
            1
        } else {
            0
        },
        resets: quota
            .resets_at
            .and_then(|at| zaplaud_core::rules::time::entry_time(at, now))
            // Na linha compacta só cabe a data (ou a hora, se renova hoje).
            .map(|at| formatted("quota_resets", &[at.split(' ').next().unwrap_or(&at)]))
            .unwrap_or_default()
            .into(),
    })
    .collect();
    let footer = state.recent_footer();
    let window_label = footer
        .days
        .map(|days| formatted("recent_window", &[&days.to_string()]))
        .unwrap_or_default();
    let loading_more = state.recent_paging.loading();
    let failed_more = state.recent_paging.failed;
    let show_footer = state.recent
        && (footer.days.is_some() || footer.can_load_more || failed_more || loading_more);
    update_ui(weak, move |window| {
        let list = window.global::<ListState>();
        list.set_connection(connection.into());
        list.set_loading(loading);
        list.set_server_notices(server_notices);
        list.set_quotas(ModelRc::new(VecModel::from(quotas)));
        list.set_terminal_allowed(terminal_allowed);
        list.set_terminal_blocked_label(strings::TERMINAL_BLOCKED.into());
        list.set_recent_window(window_label.into());
        list.set_recent_more_enabled(footer.can_load_more && !loading_more);
        list.set_recent_more_label(
            if loading_more {
                strings::RECENT_LOADING_MORE
            } else if footer.can_load_more {
                strings::RECENT_LOAD_MORE
            } else {
                ""
            }
            .into(),
        );
        list.set_recent_more_error(
            if failed_more {
                strings::RECENT_LOAD_MORE_FAILED
            } else {
                ""
            }
            .into(),
        );
        let total = rows.len() + usize::from(show_footer);
        let mut models = rows
            .into_iter()
            .map(|row| row_model(&window, row))
            .chain(show_footer.then(SessionRow::default));
        // Atualiza o modelo virtual sem trocar o viewport ao acrescentar as sessões.
        let model = list.get_rows();
        if let Some(model) = model.as_any().downcast_ref::<VecModel<SessionRow>>() {
            let previous = model.row_count();
            for (index, row) in models.by_ref().take(previous).enumerate() {
                if model.row_data(index).is_none_or(|current| row != current) {
                    model.set_row_data(index, row);
                }
            }
            if total > previous {
                model.extend(models);
            } else {
                for index in (total..previous).rev() {
                    model.remove(index);
                }
            }
        } else {
            list.set_rows(ModelRc::new(models.collect::<VecModel<_>>()));
        }
        crate::clock::refresh_list(&window);
        list.set_servers(ModelRc::new(VecModel::from(
            servers
                .into_iter()
                .map(|(origin, connection, needs_login, error)| ServerRow {
                    label: server_label(&origin).into(),
                    origin: origin.into(),
                    connection: connection.into(),
                    needs_login,
                    error: error
                        .map(|error| error_text(&error))
                        .unwrap_or_default()
                        .into(),
                })
                .collect::<Vec<_>>(),
        )));
        window.global::<LoginState>().set_can_cancel(can_cancel);
        crate::conversation::publish(&window, selected);
    });
}
fn order_marked_sessions(
    sessions: &mut Vec<(SessionItem, zaplaud_store::SessionMarks)>,
    favorites: bool,
) {
    sessions.retain(|(_, marks)| !favorites || marks.favorite);
    sessions.sort_by_key(|(_, marks)| !marks.pinned);
}

fn error_text(error: &str) -> String {
    match error {
        "changed" => strings::SESSION_CHANGED,
        "forbidden" => strings::TERMINAL_BLOCKED,
        "missing" => strings::READING_MISSING,
        "oversize" => strings::READING_OVERSIZE,
        _ => strings::NETWORK_ERROR,
    }
    .into()
}
fn row_model(window: &AppWindow, row: Row) -> SessionRow {
    let item = row.item;
    let name = item.character_name.as_deref().unwrap_or(&item.title);
    let initials = name
        .chars()
        .next()
        .map(|c| c.to_uppercase().collect::<String>())
        .unwrap_or_default();
    let hash = name
        .encode_utf16()
        .fold(0i32, |a, c| a.wrapping_mul(31).wrapping_add(c as i32));
    let colors = window.global::<AvatarColors>();
    let palette = [
        colors.get_background_0(),
        colors.get_background_1(),
        colors.get_background_2(),
        colors.get_background_3(),
        colors.get_background_4(),
    ];
    let fallback = palette[(hash & i32::MAX) as usize % 5];
    let icons = window.global::<Icons>();
    let (brand, brand_color) = match model_brand(item.model.as_deref()) {
        Some("claude") => (icons.get_ic_model_claude(), colors.get_claude()),
        Some("gemini") => (icons.get_ic_model_gemini(), colors.get_gemini()),
        Some("openai") => (
            icons.get_ic_model_openai(),
            window.global::<Theme>().get_on_surface(),
        ),
        _ => (slint::Image::default(), slint::Color::default()),
    };
    let avatar_key = item
        .avatar
        .as_ref()
        .map(|avatar| avatars::key(&item.key.origin, avatar))
        .unwrap_or_default();
    let avatar = avatars::get(&avatar_key);
    SessionRow {
        key: item.key.serialize().unwrap_or_default().into(),
        title: item.title.into(),
        subtitle: row.subtitle.into(),
        activity: row.activity.into(),
        time: row.time.into(),
        unread: if row.unread == 0 {
            String::new()
        } else if row.unread >= 99 {
            "99+".into()
        } else {
            row.unread.to_string()
        }
        .into(),
        unread_label: if row.unread == 0 {
            String::new()
        } else {
            strings::format_plural(
                "unread_replies",
                row.unread as i64,
                &[&row.unread.to_string()],
            )
            .unwrap_or_default()
        }
        .into(),
        initials: initials.into(),
        avatar,
        avatar_key: avatar_key.into(),
        brand,
        brand_color,
        fallback_color: fallback,
        selected: row.selected,
        pinned: row.marks.pinned,
        favorite: row.marks.favorite,
        search: row.search.into(),
        sub: item.sub,
        sub_last: row.sub_last,
        permission: if item.permission {
            strings::PERMISSION_PENDING
        } else {
            ""
        }
        .into(),
        codex: item.key.provider == "codex",
        working: item.agent_id.is_some()
            && item.status.as_deref() == Some("working")
            && item.status_since.is_some(),
        since: item
            .status_since
            .map(|s| s.to_string())
            .unwrap_or_default()
            .into(),
        activity_text: item.activity.unwrap_or_default().into(),
    }
}

pub fn apply_avatar(window: &AppWindow, key: &str, cache_key: String, rgba: Vec<u8>) {
    let evicted = avatars::insert(cache_key.clone(), &rgba);
    let list = window.global::<ListState>();
    let model = list.get_rows();
    for i in 0..model.row_count() {
        if let Some(mut row) = model.row_data(i) {
            if row.key == key {
                row.avatar = avatars::get(&cache_key);
                model.set_row_data(i, row);
            } else if evicted.iter().any(|key| key == row.avatar_key.as_str()) {
                row.avatar = slint::Image::default();
                model.set_row_data(i, row);
            }
        }
    }
    if window.global::<ConversationState>().get_key() == key {
        window
            .global::<ConversationState>()
            .set_avatar(avatars::get(&cache_key));
    }
}

#[cfg(test)]
mod tests {
    use super::activity_text;
    use super::order_marked_sessions;

    #[test]
    fn closed_session_uses_latest_reply_or_last_event() {
        let mut item = SessionItem {
            last_at: Some(2000),
            replies: vec![1000],
            ..Default::default()
        };
        assert_eq!(super::last_interaction(&item), Some(2000));
        item.replies.push(3000);
        assert_eq!(super::last_interaction(&item), Some(3000));
        item.last_at = None;
        assert_eq!(super::last_interaction(&item), Some(3000));
    }
    use zaplaud_core::{model::SessionItem, rules::list::visible_sessions};
    #[test]
    fn short_model_drops_provider_and_vendor() {
        assert_eq!(super::short_model("anthropic/claude-opus-5-5"), "opus-5-5");
        assert_eq!(super::short_model("openai/GPT-5.5"), "5.5");
        assert_eq!(super::short_model("x/sonnet"), "sonnet");
    }
    use zaplaud_store::SessionMarks;

    #[test]
    fn marks_partition_activity_order_without_overriding_filters() {
        let sessions: Vec<_> = (1..=4)
            .map(|last| SessionItem {
                title: last.to_string(),
                last_at: Some(last),
                agent_id: (last != 1).then(|| "agent".into()),
                ..Default::default()
            })
            .collect();
        let marked = |sessions: Vec<SessionItem>| {
            sessions
                .into_iter()
                .map(|item| {
                    let marks = SessionMarks {
                        pinned: item.title == "1" || item.title == "3",
                        favorite: item.title != "2",
                    };
                    (item, marks)
                })
                .collect::<Vec<_>>()
        };
        let none = std::collections::HashMap::new();
        let mut rows = marked(visible_sessions(&sessions, true, "", &none));
        order_marked_sessions(&mut rows, false);
        assert_eq!(
            rows.iter()
                .map(|(item, _)| item.title.as_str())
                .collect::<Vec<_>>(),
            ["3", "1", "4", "2"]
        );
        order_marked_sessions(&mut rows, true);
        assert_eq!(
            rows.iter()
                .map(|(item, _)| item.title.as_str())
                .collect::<Vec<_>>(),
            ["3", "1", "4"]
        );
        let mut rows = marked(visible_sessions(&sessions, false, "", &none));
        order_marked_sessions(&mut rows, false);
        assert_eq!(
            rows.iter()
                .map(|(item, _)| item.title.as_str())
                .collect::<Vec<_>>(),
            ["3", "4", "2"]
        );
        let mut rows = marked(visible_sessions(&sessions, true, "4", &none));
        order_marked_sessions(&mut rows, true);
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].0.title, "4");
    }

    #[test]
    fn working_line_normalizes_ellipsis_and_clamps_elapsed_time() {
        assert_eq!(
            activity_text(Some(" Analisando... "), Some(1_000), 2_000),
            "Analisando… (0:01)"
        );
        assert_eq!(
            activity_text(Some("Analisando"), Some(2_000), 1_000),
            "Analisando… (0:00)"
        );
        assert_eq!(activity_text(Some("Analisando…"), None, 0), "Analisando…");
    }
}
