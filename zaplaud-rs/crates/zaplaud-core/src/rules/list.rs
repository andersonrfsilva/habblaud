use crate::model::{
    AccountQuota, ReadingState, RecentWindow, SEVEN_DAYS_MS, SessionItem, SessionKey,
    SessionSearchHit,
};
use std::collections::HashMap;

pub const RECENT_MAX_STEP: u8 = 4;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct RecentFooter {
    pub days: Option<u32>,
    pub can_load_more: bool,
}

/// Resume a última janela bem-sucedida de cada servidor.
pub fn recent_footer(step: u8, windows: impl IntoIterator<Item = RecentWindow>) -> RecentFooter {
    let mut footer = RecentFooter::default();
    for window in windows {
        footer.days = footer.days.max(window.days);
        footer.can_load_more |= step < window.max_step.unwrap_or(1).min(RECENT_MAX_STEP);
    }
    footer
}

#[derive(Debug)]
pub struct RecentPaging {
    step: u8,
    previous: Option<u8>,
    pub failed: bool,
}

impl Default for RecentPaging {
    fn default() -> Self {
        Self {
            step: 1,
            previous: None,
            failed: false,
        }
    }
}

impl RecentPaging {
    pub fn step(&self) -> u8 {
        self.step
    }

    pub fn loading(&self) -> bool {
        self.previous.is_some()
    }

    pub fn display_step(&self) -> u8 {
        self.previous.unwrap_or(self.step)
    }

    pub fn start(&mut self) -> Option<u8> {
        if self.loading() || self.step >= RECENT_MAX_STEP {
            return None;
        }
        self.previous = Some(self.step);
        self.step += 1;
        self.failed = false;
        Some(self.step)
    }

    pub fn finish(&mut self, any_success: bool) {
        if let Some(previous) = self.previous.take() {
            self.failed = !any_success;
            if self.failed {
                self.step = previous;
            }
        }
    }
}

/// A última resposta prevalece sobre o evento; empates mantêm a ordem original.
pub fn by_last_message(sessions: &[SessionItem]) -> Vec<SessionItem> {
    let mut ordered = sessions.to_vec();
    ordered
        .sort_by_key(|s| std::cmp::Reverse(s.replies.last().copied().or(s.last_at).unwrap_or(0)));
    ordered
}

pub fn unread_count(replies: &[i64], seen_at: Option<i64>) -> usize {
    seen_at.map_or(0, |seen| replies.iter().filter(|at| **at > seen).count())
}

pub fn is_loading(state: &ReadingState, needs_login: bool) -> bool {
    !needs_login && state.connection == "connecting" && state.sessions.is_empty()
}

pub fn updated_seen(
    seen: &HashMap<String, i64>,
    ids: &[String],
    open_id: Option<&str>,
    now: i64,
) -> Option<HashMap<String, i64>> {
    let mut next = seen.clone();
    for id in ids {
        next.entry(id.clone()).or_insert(now);
    }
    if let Some(id) = open_id
        && next.get(id).copied().unwrap_or(0) < now
    {
        next.insert(id.into(), now);
    }
    (next != *seen).then_some(next)
}

/// O iterador mantém a ordem de cadastro das origens, sem deduplicar sessões.
pub fn merge_sessions<'a>(
    states: impl IntoIterator<Item = (&'a str, &'a ReadingState)>,
    filter: Option<&str>,
) -> Vec<SessionItem> {
    states
        .into_iter()
        .filter(|(origin, _)| filter.is_none_or(|f| *origin == f))
        .flat_map(|(_, state)| state.sessions.iter().cloned())
        .collect()
}

pub fn search_matches(session: &SessionItem, query: &str) -> bool {
    let query = query.to_lowercase();
    [
        Some(session.title.as_str()),
        session.character_name.as_deref(),
        session.agent_name.as_deref(),
        session.project.as_deref(),
        Some(&session.key.provider),
        Some(&session.key.account),
    ]
    .into_iter()
    .flatten()
    .any(|s| s.to_lowercase().contains(&query))
}

/// `hits`: sessões em que a busca do servidor achou a frase nos prompts ou respostas.
pub fn visible_sessions(
    sessions: &[SessionItem],
    recent: bool,
    query: &str,
    hits: &HashMap<SessionKey, SessionSearchHit>,
) -> Vec<SessionItem> {
    by_last_message(
        &sessions
            .iter()
            .filter(|s| {
                (recent || s.agent_id.is_some())
                    && (hits.contains_key(&s.key) || search_matches(s, query))
            })
            .cloned()
            .collect::<Vec<_>>(),
    )
}

pub fn server_label(origin: &str) -> String {
    url::Url::parse(origin)
        .map(|url| {
            let host = url.host_str().unwrap_or_default();
            match url.port() {
                Some(port) => format!("{host}:{port}"),
                None => host.into(),
            }
        })
        .unwrap_or_else(|_| origin.into())
}

pub fn combined_connection<'a>(
    states: impl IntoIterator<Item = (&'a ReadingState, bool)>,
) -> &'static str {
    let mut connecting = false;
    for (state, needs_login) in states {
        if needs_login || state.connection == "offline" {
            return "offline";
        }
        connecting |= state.connection == "connecting";
    }
    if connecting {
        "connecting"
    } else {
        "connected"
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct WeeklyQuota {
    pub label: String,
    pub utilization: f64,
    pub resets_at: Option<i64>,
    pub exhausted: bool,
}

/// Uma linha por provedor com a janela de 7 dias mais gasta: é ela que bloqueia primeiro.
/// Provedores repetidos (várias contas ou servidores lendo o mesmo omp) entram uma vez.
pub fn weekly_quotas<'a>(accounts: impl IntoIterator<Item = &'a AccountQuota>) -> Vec<WeeklyQuota> {
    let mut out: Vec<WeeklyQuota> = Vec::new();
    for account in accounts {
        for group in &account.groups {
            let label = group
                .provider
                .as_deref()
                .map_or_else(|| account.name.clone(), super::composer::provider_label);
            let worst = group
                .limits
                .iter()
                .filter(|limit| limit.window_ms == Some(SEVEN_DAYS_MS))
                .filter_map(|limit| Some((limit, limit.utilization?)))
                .max_by(|a, b| a.1.total_cmp(&b.1));
            let Some((limit, utilization)) = worst else {
                continue;
            };
            let quota = WeeklyQuota {
                label,
                utilization,
                resets_at: limit.resets_at,
                exhausted: limit.exhausted,
            };
            match out.iter_mut().find(|q| q.label == quota.label) {
                Some(old) if old.utilization < quota.utilization => *old = quota,
                Some(_) => {}
                None => out.push(quota),
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recent_footer_uses_largest_window_and_any_server_with_more() {
        let old = RecentWindow {
            days: Some(7),
            step: None,
            max_step: None,
        };
        let capped = RecentWindow {
            days: Some(365),
            step: Some(4),
            max_step: Some(4),
        };
        let expandable = RecentWindow {
            days: Some(30),
            step: Some(2),
            max_step: Some(4),
        };
        assert_eq!(recent_footer(1, []), RecentFooter::default());
        assert!(!recent_footer(1, [old]).can_load_more);
        assert!(!recent_footer(4, [old, capped]).can_load_more);
        assert_eq!(
            recent_footer(2, [expandable, old, capped]),
            RecentFooter {
                days: Some(365),
                can_load_more: true,
            }
        );
    }

    #[test]
    fn recent_paging_keeps_last_known_window_when_only_legacy_server_succeeds() {
        let updated = RecentWindow {
            days: Some(7),
            step: Some(1),
            max_step: Some(4),
        };
        let legacy = RecentWindow {
            days: Some(7),
            step: None,
            max_step: None,
        };
        let mut paging = RecentPaging::default();
        assert_eq!(paging.start(), Some(2));
        let responses = [None, Some(legacy)];
        paging.finish(responses.iter().any(Option::is_some));
        let windows = [updated, legacy]
            .into_iter()
            .zip(responses)
            .map(|(previous, response)| response.unwrap_or(previous));
        assert_eq!(paging.step(), 2);
        assert!(!paging.failed);
        assert_eq!(
            recent_footer(paging.step(), windows),
            RecentFooter {
                days: Some(7),
                can_load_more: true,
            }
        );
        assert_eq!(paging.start(), Some(3));
        paging.finish(true);
        let updated = RecentWindow {
            days: Some(90),
            step: Some(3),
            ..updated
        };
        assert_eq!(
            recent_footer(paging.step(), [updated, legacy]).days,
            Some(90)
        );
    }

    #[test]
    fn recent_paging_rolls_back_on_total_failure_and_stops_at_four() {
        let mut paging = RecentPaging::default();
        assert_eq!(paging.step(), 1);
        assert_eq!(paging.start(), Some(2));
        assert!(paging.loading());
        assert_eq!(paging.start(), None);
        paging.finish(false);
        assert_eq!(paging.step(), 1);
        assert!(paging.failed);
        assert!(!paging.loading());
        for next in 2..=4 {
            assert_eq!(paging.start(), Some(next));
            assert!(!paging.failed);
            paging.finish(true);
        }
        assert_eq!(paging.step(), 4);
        assert_eq!(paging.start(), None);
        assert!(!paging.loading());
    }
    fn session(id: &str, last: Option<i64>, replies: &[i64]) -> SessionItem {
        SessionItem {
            title: id.into(),
            last_at: last,
            replies: replies.into(),
            ..Default::default()
        }
    }
    #[test]
    fn loading_requires_an_authenticated_empty_connection() {
        let mut state = ReadingState {
            connection: "connecting".into(),
            ..Default::default()
        };
        assert!(is_loading(&state, false));
        assert!(!is_loading(&state, true));
        state.sessions.push(session("cached", None, &[]));
        assert!(!is_loading(&state, false));
        state.sessions.clear();
        state.connection = "offline".into();
        assert!(!is_loading(&state, false));
    }
    #[test]
    fn unread_is_strict_and_keeps_duplicates() {
        assert_eq!(unread_count(&[10, 20, 20, 30], None), 0);
        assert_eq!(unread_count(&[10, 20, 20, 30], Some(10)), 3);
        assert_eq!(unread_count(&[10, 20], Some(20)), 0);
    }
    #[test]
    fn marks_initialize_without_regressing() {
        let marks = HashMap::from([("old".into(), 100)]);
        let next = updated_seen(&marks, &["new".into()], Some("old"), 90).unwrap();
        assert_eq!(next["new"], 90);
        assert_eq!(next["old"], 100);
        assert!(updated_seen(&next, &["new".into()], Some("old"), 90).is_none());
        assert_eq!(
            updated_seen(&next, &[], Some("absent"), 110).unwrap()["absent"],
            110
        );
    }
    #[test]
    fn ordering_uses_last_reply_not_max_or_event() {
        let ordered = by_last_message(&[
            session("fallback", Some(50), &[]),
            session("reply", Some(95), &[100, 90]),
            session("empty", None, &[]),
            session("tie", Some(90), &[]),
        ]);
        assert_eq!(
            ordered.iter().map(|s| s.title.as_str()).collect::<Vec<_>>(),
            ["reply", "tie", "fallback", "empty"]
        );
    }
    #[test]
    fn servers_keep_identity_and_order() {
        let a = ReadingState {
            sessions: vec![session("a", None, &[])],
            ..Default::default()
        };
        let b = ReadingState {
            sessions: vec![session("b", None, &[])],
            ..Default::default()
        };
        assert_eq!(merge_sessions([("a", &a), ("b", &b)], None).len(), 2);
        assert_eq!(
            merge_sessions([("a", &a), ("b", &b)], Some("b"))[0].title,
            "b"
        );
        assert!(merge_sessions([("a", &a)], Some("unknown")).is_empty());
        assert_eq!(server_label("https://example.com:443"), "example.com");
        assert_eq!(server_label("http://[::1]:14785"), "[::1]:14785");
    }
    #[test]
    fn recent_includes_open_and_search_does_not_trim() {
        let mut open = session("Title", None, &[]);
        open.agent_id = Some("agent".into());
        open.project = Some("/Project/Deep".into());
        let mut closed = session("closed", None, &[]);
        closed.key.session_id = "closed".into();
        let all = [open, closed];
        let none = HashMap::new();
        assert_eq!(visible_sessions(&all, false, "", &none).len(), 1);
        assert_eq!(visible_sessions(&all, true, "", &none).len(), 2);
        assert_eq!(visible_sessions(&all, true, "PROJECT", &none).len(), 1);
        assert!(visible_sessions(&all, true, " Title", &none).is_empty());
        // Achada pelo servidor nas mensagens: entra mesmo sem casar título ou projeto, mas não fura a aba Abertas.
        let closed = all[1].key.clone();
        let hits = HashMap::from([(
            closed.clone(),
            SessionSearchHit {
                key: closed,
                role: "user".into(),
                snippet: "x".into(),
                count: 1,
            },
        )]);
        assert_eq!(visible_sessions(&all, true, "relatório", &hits).len(), 1);
        assert!(visible_sessions(&all, false, "relatório", &hits).is_empty());
    }

    #[test]
    fn weekly_quota_keeps_the_most_used_seven_day_window_per_provider() {
        let week = SEVEN_DAYS_MS;
        let omp = |id: &str, used: f64| {
            AccountQuota::parse(&serde_json::json!({"id": id, "usage": {"ompProviders": [
                {"provider": "anthropic", "limits": [
                    {"label": "5h", "windowMs": 18_000_000, "utilization": 99},
                    {"label": "Semana", "windowMs": week, "utilization": used, "resetsAt": 1_000},
                    {"label": "Opus", "windowMs": week, "utilization": used / 2.0}
                ]},
                {"provider": "ollama", "limits": [], "note": "local"}
            ]}}))
            .unwrap()
        };
        let claude = AccountQuota::parse(&serde_json::json!({"id": "c", "name": "Claude Max",
            "usage": {"fiveHour": {"utilization": 10}, "sevenDay": {"utilization": 42}}}))
        .unwrap();
        // Cota do tenant: janelas legadas com o provedor nomeado, em duas contas do mesmo servidor.
        let tenant = |id: &str| {
            AccountQuota::parse(&serde_json::json!({"id": id, "name": "ZeroClaw", "provider": "zeroclaw",
                "usage": {"ompProvider": "xlinx", "fiveHour": {"utilization": 5}, "sevenDay": {"utilization": 61}}}))
            .unwrap()
        };
        let accounts = [
            omp("a", 30.0),
            omp("b", 80.0),
            claude,
            tenant("z1"),
            tenant("z2"),
        ];
        let quotas = weekly_quotas(&accounts);
        assert_eq!(
            quotas
                .iter()
                .map(|q| (q.label.as_str(), q.utilization))
                .collect::<Vec<_>>(),
            [("Anthropic", 80.0), ("Claude Max", 42.0), ("XLinx", 61.0)]
        );
        assert_eq!(quotas[0].resets_at, Some(1_000));
    }
}
