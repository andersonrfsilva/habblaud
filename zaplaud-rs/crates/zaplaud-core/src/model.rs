use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FileRoot {
    pub path: String,
    pub label: String,
    pub room_id: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FileEntry {
    pub name: String,
    #[serde(rename = "type")]
    pub entry_type: String,
    pub size: u64,
    /// Milissegundos desde 1970, incluindo a fração retornada pelo sistema de arquivos.
    pub mtime: f64,
    pub kind: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FileListing {
    pub path: String,
    pub root: String,
    pub entries: Vec<FileEntry>,
    pub truncated: bool,
}

#[derive(Debug, PartialEq, Eq)]
pub struct Delivery {
    pub id: String,
    pub provider: String,
    pub account: String,
    pub session_id: String,
    pub request: String,
    pub headline: String,
    pub summary: Option<String>,
    pub text: String,
    pub finished_at: i64,
    pub attachments: Vec<DeliveryAttachment>,
}

#[derive(Debug, PartialEq, Eq)]
pub struct DeliveryAttachment {
    pub id: String,
    pub name: String,
    pub kind: String,
    pub caption: Option<String>,
}

pub fn parse_deliveries(data: &[u8]) -> Result<Vec<Delivery>, serde_json::Error> {
    fn take_string(fields: &mut Map<String, Value>, name: &str) -> Option<String> {
        match fields.remove(name)? {
            Value::String(text) => Some(text),
            value => primitive(&value),
        }
    }

    fn take_objects(
        fields: &mut Map<String, Value>,
        name: &str,
    ) -> impl Iterator<Item = Map<String, Value>> {
        match fields.remove(name) {
            Some(Value::Array(items)) => items,
            _ => Vec::new(),
        }
        .into_iter()
        .filter_map(|value| match value {
            Value::Object(item) => Some(item),
            _ => None,
        })
    }

    let mut root: Map<String, Value> = serde_json::from_slice(data)?;
    Ok(take_objects(&mut root, "deliveries")
        .filter_map(|mut item| {
            Some(Delivery {
                id: take_string(&mut item, "id").filter(|text| !text.is_empty())?,
                provider: take_string(&mut item, "provider").unwrap_or_else(|| "claude".into()),
                account: take_string(&mut item, "account").filter(|text| !text.is_empty())?,
                session_id: take_string(&mut item, "sessionId").filter(|text| !text.is_empty())?,
                request: take_string(&mut item, "request").unwrap_or_default(),
                headline: take_string(&mut item, "headline").unwrap_or_default(),
                summary: take_string(&mut item, "summary"),
                text: take_string(&mut item, "text").unwrap_or_default(),
                finished_at: item
                    .get("finishedAt")
                    .and_then(|value| value.as_i64().or_else(|| value.as_str()?.parse().ok()))
                    .unwrap_or_default(),
                attachments: take_objects(&mut item, "attachments")
                    .filter_map(|mut attachment| {
                        Some(DeliveryAttachment {
                            id: take_string(&mut attachment, "id")
                                .filter(|text| !text.is_empty())?,
                            name: take_string(&mut attachment, "name")
                                .filter(|text| !text.is_empty())?,
                            kind: take_string(&mut attachment, "kind").unwrap_or_default(),
                            caption: take_string(&mut attachment, "caption"),
                        })
                    })
                    .collect(),
            })
        })
        .collect())
}

pub fn deliveries_of(mut deliveries: Vec<Delivery>, key: &SessionKey) -> Vec<Delivery> {
    deliveries.retain(|item| {
        item.provider == key.provider
            && item.account == key.account
            && item.session_id == key.session_id
    });
    deliveries
}

/// Menor busca que o servidor aceita em `GET /api/sessions/search`.
pub const SESSION_SEARCH_MIN: usize = 2;

/// Sessão em que a busca achou a frase num prompt (`role` = "user") ou numa resposta; `snippet` tem uma linha.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SessionSearchHit {
    pub key: SessionKey,
    pub role: String,
    pub snippet: String,
    pub count: i64,
}

pub fn parse_session_search(
    origin: &str,
    data: &str,
) -> Result<Vec<SessionSearchHit>, serde_json::Error> {
    let value = root(data)?;
    Ok(objects(&value, "hits")
        .filter_map(|hit| {
            Some(SessionSearchHit {
                key: SessionKey {
                    origin: origin.into(),
                    provider: string(hit, "provider").unwrap_or_else(|| "claude".into()),
                    account: string(hit, "account")?,
                    session_id: string(hit, "sessionId")?,
                },
                role: string(hit, "role").unwrap_or_else(|| "assistant".into()),
                snippet: string(hit, "snippet").unwrap_or_default(),
                count: integer(hit, "count").unwrap_or(1),
            })
        })
        .collect())
}

pub const NEW_CAST_PREFIX: &str = "novo-";
pub const MAX_ATTACHMENT_SIZE: i64 = 15 * 1024 * 1024;
pub const MAX_ATTACHMENTS: usize = 5;
pub const ASIDE_QUESTION_MAX: usize = 20_000;
pub const DELIVER_MODES: [&str; 3] = ["aside", "followUp", "steer"];
pub const VIEWS: [&str; 3] = ["all", "prompts", "no_tools"];
pub const THEMES: [&str; 3] = ["system", "light", "dark"];
pub const EDITABLE_ROLES: [&str; 5] = ["default", "task", "plan", "advisor", "tiny"];
pub const THINKING_LEVELS: [&str; 7] = ["off", "minimal", "low", "medium", "high", "xhigh", "max"];

// O Kotlin aceita o conteúdo de qualquer primitivo, não apenas strings JSON.
pub(crate) fn string(o: &Value, name: &str) -> Option<String> {
    primitive(o.get(name)?)
}
fn primitive(value: &Value) -> Option<String> {
    match value {
        Value::String(s) => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}
pub(crate) fn integer(o: &Value, name: &str) -> Option<i64> {
    string(o, name)?.parse().ok()
}
fn timestamp(o: &Value, name: &str) -> Option<i64> {
    let value = string(o, name)?.parse::<f64>().ok()?;
    (value >= 1.0 && value < i64::MAX as f64).then_some(value as i64)
}
pub(crate) fn flag(o: &Value, name: &str) -> bool {
    matches!(o.get(name), Some(Value::Bool(true)))
        || o.get(name).and_then(Value::as_str) == Some("true")
}
pub(crate) fn objects<'a>(o: &'a Value, name: &str) -> impl Iterator<Item = &'a Value> {
    o.get(name)
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter(|v| v.is_object())
}
/// Preço de um modelo em US$ por 1M tokens (entrada e saída).
#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct ModelPrice {
    pub input: f64,
    pub output: f64,
}
/// `modelPrices` do agente: só entradas com os dois números finitos >= 0.
fn model_prices(o: &Value) -> BTreeMap<String, ModelPrice> {
    let price = |v: &Value, k: &str| {
        v.get(k)
            .and_then(Value::as_f64)
            .filter(|n| n.is_finite() && *n >= 0.0)
    };
    o.get("modelPrices")
        .and_then(Value::as_object)
        .into_iter()
        .flatten()
        .filter_map(|(id, v)| {
            Some((
                id.clone(),
                ModelPrice {
                    input: price(v, "input")?,
                    output: price(v, "output")?,
                },
            ))
        })
        .collect()
}
/// `modelIntelligence` do agente: índice do Artificial Analysis, só números finitos de 0 a 100 (arredondados).
fn model_intelligence(o: &Value) -> BTreeMap<String, u8> {
    o.get("modelIntelligence")
        .and_then(Value::as_object)
        .into_iter()
        .flatten()
        .filter_map(|(id, v)| {
            let n = v.as_f64().filter(|n| (0.0..=100.0).contains(n))?;
            Some((id.clone(), n.round() as u8))
        })
        .collect()
}
#[derive(Clone, Debug, Default, PartialEq)]
pub struct ModelCatalog {
    pub version: String,
    pub models: Vec<String>,
    pub non_zdr_models: HashSet<String>,
    pub prices: BTreeMap<String, ModelPrice>,
    pub intelligence: BTreeMap<String, u8>,
}
impl ModelCatalog {
    pub fn parse(value: &Value) -> Option<Self> {
        Some(Self {
            version: string(value, "version")?,
            models: strings(value, "models"),
            non_zdr_models: strings(value, "nonZdrModels"),
            prices: model_prices(value),
            intelligence: model_intelligence(value),
        })
    }
    pub fn apply(&self, item: &mut SessionItem) {
        item.models.clone_from(&self.models);
        item.non_zdr_models.clone_from(&self.non_zdr_models);
        item.model_prices.clone_from(&self.prices);
        item.model_intelligence.clone_from(&self.intelligence);
    }
}

fn strings<T: FromIterator<String>>(o: &Value, name: &str) -> T {
    o.get(name)
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter_map(|v| v.as_str().map(str::to_owned))
        .collect()
}
fn root(data: &str) -> Result<Value, serde_json::Error> {
    serde_json::from_str::<Map<String, Value>>(data).map(Value::Object)
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionKey {
    pub origin: String,
    pub provider: String,
    pub account: String,
    pub session_id: String,
}
impl SessionKey {
    pub fn serialize(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }
    pub fn deserialize(data: &str) -> Result<Self, serde_json::Error> {
        let o = root(data)?;
        let required = |name| {
            string(&o, name).ok_or_else(|| {
                <serde_json::Error as serde::de::Error>::custom(format!(
                    "campo obrigatório: {name}"
                ))
            })
        };
        Ok(Self {
            origin: required("origin")?,
            provider: required("provider")?,
            account: required("account")?,
            session_id: required("sessionId")?,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Avatar {
    pub seed: i64,
    pub look: String,
    pub kind: String,
    pub parts: Option<String>,
}
impl Avatar {
    pub fn parse(o: &Value) -> Option<Self> {
        let seed = integer(o, "seed").filter(|n| (0..=0xffff_ffff).contains(n))?;
        let look = string(o, "look").filter(|s| s == "f" || s == "m")?;
        Some(Self {
            seed,
            look,
            kind: if string(o, "kind").as_deref() == Some("sub") {
                "sub"
            } else {
                "main"
            }
            .into(),
            parts: o
                .get("parts")
                .filter(|v| v.is_object())
                .map(Value::to_string),
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TaskStatus {
    Pending,
    InProgress,
    Completed,
    Abandoned,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AgentTask {
    pub id: String,
    pub title: String,
    pub status: TaskStatus,
    pub active_form: Option<String>,
    pub phase: Option<String>,
}

impl AgentTask {
    fn parse(value: &Value) -> Option<Self> {
        let field = |key| value.get(key)?.as_str();
        let status = match field("status")? {
            "pending" => TaskStatus::Pending,
            "in_progress" => TaskStatus::InProgress,
            "completed" => TaskStatus::Completed,
            "abandoned" => TaskStatus::Abandoned,
            _ => return None,
        };
        Some(Self {
            id: field("id")?.into(),
            title: field("title")?.into(),
            status,
            active_form: field("activeForm").map(str::to_owned),
            phase: field("phase").map(str::to_owned),
        })
    }

    pub fn display_title(&self) -> &str {
        if self.status == TaskStatus::InProgress {
            self.active_form.as_deref().unwrap_or(&self.title)
        } else {
            &self.title
        }
    }
}

fn parse_tasks(value: &Value) -> Option<Vec<AgentTask>> {
    Some(
        value
            .get("tasks")?
            .as_array()?
            .iter()
            .filter_map(AgentTask::parse)
            .collect(),
    )
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct AgentStats {
    pub tool_calls: Option<i64>,
    pub tokens_in: Option<i64>,
    pub tokens_out: Option<i64>,
    #[serde(rename = "costUSD")]
    pub cost_usd: Option<f64>,
    pub lines_added: Option<i64>,
    pub lines_removed: Option<i64>,
    pub subagents: Option<i64>,
}

impl AgentStats {
    fn parse(agent: &Value) -> Option<Self> {
        let stats = agent.get("stats").filter(|value| value.is_object())?;
        let count = |name: &str| {
            let value = stats.get(name)?;
            value
                .as_i64()
                .or_else(|| value.as_str()?.parse().ok())
                .filter(|n| *n >= 0)
        };
        Some(Self {
            tool_calls: count("toolCalls"),
            tokens_in: count("tokensIn"),
            tokens_out: count("tokensOut"),
            cost_usd: stats
                .get("costUSD")
                .and_then(|value| value.as_f64().or_else(|| value.as_str()?.parse().ok()))
                .filter(|value| value.is_finite() && *value >= 0.),
            lines_added: count("linesAdded"),
            lines_removed: count("linesRemoved"),
            subagents: count("subagents"),
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ContextParts {
    pub system: i64,
    pub user: i64,
    pub assistant: i64,
    pub thinking: i64,
    pub tools: i64,
}

impl ContextParts {
    pub fn values(self) -> [i64; 5] {
        [
            self.system,
            self.user,
            self.assistant,
            self.thinking,
            self.tools,
        ]
    }

    fn parse(context: &Value, tokens: i64) -> Option<Self> {
        let parts = context.get("parts")?;
        let count = |key: &str| {
            let value = parts.get(key)?;
            value
                .as_i64()
                .or_else(|| value.as_str()?.parse().ok())
                .filter(|n| *n >= 0)
        };
        let parts = Self {
            system: count("system")?,
            user: count("user")?,
            assistant: count("assistant")?,
            thinking: count("thinking")?,
            tools: count("tools")?,
        };
        let total = parts
            .values()
            .into_iter()
            .try_fold(0_i64, i64::checked_add)?;
        (total == tokens).then_some(parts)
    }
}

fn context_tokens(context: &Value) -> Option<i64> {
    integer(context, "tokens").filter(|n| *n >= 0)
}

fn context_window(context: &Value) -> Option<i64> {
    integer(context, "window").filter(|n| *n > 0)
}

fn transcript_size(value: &Value) -> Option<i64> {
    integer(value, "size").filter(|n| *n >= 0)
}

#[derive(Debug, Default, PartialEq)]
pub struct SessionSummary {
    pub title: Option<String>,
    pub project: Option<String>,
    pub first_at: Option<i64>,
    pub last_at: Option<i64>,
    pub size: Option<i64>,
    pub model: Option<String>,
    pub thinking: Option<String>,
    pub git_branch: Option<String>,
    pub stats: Option<AgentStats>,
    pub context_tokens: Option<i64>,
    pub context_window: Option<i64>,
    pub tasks: Option<Vec<AgentTask>>,
}

impl SessionSummary {
    pub(crate) fn parse(value: &Value) -> Option<Self> {
        let context = value.as_object()?.get("context");
        Some(Self {
            title: string(value, "title"),
            project: string(value, "project"),
            first_at: timestamp(value, "firstAt"),
            last_at: timestamp(value, "lastAt"),
            size: transcript_size(value),
            model: string(value, "model"),
            thinking: string(value, "thinking"),
            git_branch: string(value, "gitBranch"),
            stats: AgentStats::parse(value),
            context_tokens: context.and_then(context_tokens),
            context_window: context.and_then(context_window),
            tasks: parse_tasks(value),
        })
    }
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct SessionItem {
    pub key: SessionKey,
    pub agent_id: Option<String>,
    pub title: String,
    pub project: Option<String>,
    pub resume_project: Option<String>,
    pub resume_project_required: bool,
    pub has_project_binding: bool,
    pub status: Option<String>,
    pub activity: Option<String>,
    pub permission: bool,
    pub agent_name: Option<String>,
    pub can_message: bool,
    pub permission_id: Option<String>,
    pub last_at: Option<i64>,
    pub transcript_size: Option<i64>,
    pub avatar: Option<Avatar>,
    pub cast: Option<String>,
    pub cast_opened: bool,
    pub permission_question: bool,
    pub character_name: Option<String>,
    pub context_tokens: Option<i64>,
    pub context_window: Option<i64>,
    pub context_parts: Option<ContextParts>,
    pub model: Option<String>,
    pub thinking: Option<String>,
    pub model_catalog: Option<String>,
    pub models: Vec<String>,
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub skills_available: bool,
    pub non_zdr_models: HashSet<String>,
    /// Preço (US$ por 1M tokens) de modelos de `models`, informado pelo mod do omp ou do Command Code.
    pub model_prices: BTreeMap<String, ModelPrice>,
    /// Índice de inteligência do Artificial Analysis (0–100) de modelos de `models`.
    pub model_intelligence: BTreeMap<String, u8>,
    /// Sugestões do omp para a próxima mensagem (a mais provável primeiro); só no principal ao vivo.
    pub predictions: Vec<String>,
    pub subagents: Vec<SubAgent>,
    pub sub: bool,
    pub replies: Vec<i64>,
    pub status_since: Option<i64>,
    pub started_at: Option<i64>,
    pub stats: Option<AgentStats>,
    pub git_branch: Option<String>,
    pub role: Option<String>,
    pub task: Option<String>,
    pub tasks: Vec<AgentTask>,
    pub parent_key: Option<SessionKey>,
    pub server_session_id: Option<String>,
}
impl SessionItem {
    pub fn parse(
        origin: &str,
        o: &Value,
        project: Option<String>,
        server_now: i64,
        now: i64,
    ) -> Option<Self> {
        let account = string(o, "account")?;
        let session_id = string(o, "sessionId")?;
        let permission = o.get("permission").filter(|v| v.is_object());
        let activity = o.get("activity").filter(|v| v.is_object()).and_then(|v| {
            string(v, "summary")
                .or_else(|| string(v, "text"))
                .or_else(|| string(v, "description"))
        });
        let context = o.get("context");
        let context_tokens = context.and_then(context_tokens);
        let is_omp = string(o, "provider").as_deref() == Some("omp");
        let has_binding = is_omp && o.get("projectBinding").is_some();
        let binding = has_binding.then(|| o.get("projectBinding").filter(|v| v.is_object())).flatten();
        let bound_root = binding
            .filter(|v| string(v, "state").as_deref() == Some("bound"))
            .and_then(|v| string(v, "root"))
            .filter(|v| v.starts_with('/'));
        let resume_project = if is_omp {
            string(o, "cwd").or_else(|| string(o, "project"))
        } else {
            project.clone().or_else(|| string(o, "project"))
        };
        Some(Self {
            key: SessionKey {
                origin: origin.into(),
                provider: string(o, "provider").unwrap_or_else(|| "claude".into()),
                account,
                session_id: session_id.clone(),
            },
            agent_id: string(o, "id").or_else(|| string(o, "agentId")),
            title: string(o, "title")
                .or_else(|| string(o, "name"))
                .unwrap_or(session_id),
            project: bound_root.or_else(|| project.clone()).or_else(|| string(o, "project")),
            resume_project: resume_project.or_else(|| (!has_binding).then_some(project).flatten()),
            resume_project_required: has_binding,
            has_project_binding: has_binding,
            status: string(o, "status"),
            activity,
            permission: permission.is_some(),
            agent_name: string(o, "name"),
            can_message: flag(o, "canMessage"),
            permission_id: permission.and_then(|v| string(v, "id")),
            last_at: timestamp(o, "lastEventAt").or_else(|| timestamp(o, "lastAt")),
            transcript_size: transcript_size(o),
            avatar: Avatar::parse(o),
            cast: string(o, "cast"),
            cast_opened: flag(o, "castOpened"),
            permission_question: permission
                .is_some_and(|v| objects(v, "questions").next().is_some()),
            character_name: if string(o, "kind").as_deref() == Some("main") {
                string(o, "name")
            } else {
                None
            },
            context_tokens,
            context_window: context.and_then(context_window),
            context_parts: context.and_then(|v| ContextParts::parse(v, context_tokens?)),
            model: string(o, "model"),
            thinking: string(o, "thinking"),
            model_catalog: string(o, "modelCatalog"),
            models: strings(o, "models"),
            skills_available: is_omp
                && string(o, "kind").as_deref() == Some("main")
                && string(o, "parentId").is_none()
                && o.get("skillsAvailable").and_then(Value::as_bool) == Some(true),
            non_zdr_models: strings(o, "nonZdrModels"),
            model_prices: model_prices(o),
            model_intelligence: model_intelligence(o),
            predictions: strings(o, "prediction"),
            role: string(o, "role"),
            task: (string(o, "kind").as_deref() == Some("sub"))
                .then(|| string(o, "title"))
                .flatten(),
            tasks: parse_tasks(o).unwrap_or_default(),
            server_session_id: string(o, "sessionId"),
            replies: o
                .get("replies")
                .and_then(Value::as_array)
                .into_iter()
                .flatten()
                .filter_map(|v| primitive(v)?.parse().ok())
                .collect(),
            status_since: integer(o, "statusSince")
                .filter(|n| *n > 0)
                .map(|n| local_time(n, server_now, now)),
            started_at: integer(o, "startedAt")
                .filter(|n| *n > 0)
                .map(|n| local_time(n, server_now, now))
                .or_else(|| timestamp(o, "firstAt")),
            stats: AgentStats::parse(o),
            git_branch: string(o, "gitBranch"),
            ..Self::default()
        })
    }
    pub fn resume_project(&self) -> Option<&str> {
        self.resume_project.as_deref().or_else(|| {
            (!self.resume_project_required).then_some(self.project.as_deref()).flatten()
        })
    }
    pub fn live_or_closed(mut self) -> Self {
        if self.status.as_deref() == Some("offline") {
            self.agent_id = None;
            self.can_message = false;
        }
        self
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SubAgent {
    pub id: String,
    pub name: String,
    pub avatar: Option<Avatar>,
    pub advisor: bool,
    pub activity: Option<String>,
    #[serde(default)]
    pub role: Option<String>,
    #[serde(default)]
    pub task: Option<String>,
    #[serde(default)]
    pub model: Option<String>,
    #[serde(default)]
    pub thinking: Option<String>,
    #[serde(default)]
    pub context_tokens: Option<i64>,
    #[serde(default)]
    pub context_window: Option<i64>,
    #[serde(default)]
    pub context_parts: Option<ContextParts>,
    #[serde(default)]
    pub status_since: Option<i64>,
    #[serde(default)]
    pub started_at: Option<i64>,
    #[serde(default)]
    pub stats: Option<AgentStats>,
    #[serde(default)]
    pub git_branch: Option<String>,
    #[serde(default)]
    pub last_at: Option<i64>,
    #[serde(default)]
    pub session_id: Option<String>,
}
pub fn sub_session(parent: &SessionItem, sub: &SubAgent) -> SessionItem {
    let mut key = parent.key.clone();
    key.session_id = format!("{}/{}", key.session_id, sub.id);
    SessionItem {
        key,
        agent_id: Some(sub.id.clone()),
        title: sub.name.clone(),
        project: parent.project.clone(),
        status: Some("working".into()),
        activity: sub.activity.clone(),
        avatar: sub.avatar.clone(),
        character_name: Some(sub.name.clone()),
        sub: true,
        role: sub.role.clone(),
        task: sub.task.clone(),
        model: sub.model.clone(),
        thinking: sub.thinking.clone(),
        context_tokens: sub.context_tokens,
        context_window: sub.context_window,
        context_parts: sub.context_parts,
        status_since: sub.status_since,
        started_at: sub.started_at,
        stats: sub.stats,
        git_branch: sub.git_branch.clone(),
        last_at: sub.last_at,
        parent_key: Some(parent.key.clone()),
        server_session_id: sub.session_id.clone(),
        ..SessionItem::default()
    }
}
pub fn local_time(server: i64, server_now: i64, now: i64) -> i64 {
    if server_now <= 0 {
        server
    } else {
        server + (((now as f64 - server_now as f64) / 1000.0 + 0.5).floor() as i64) * 1000
    }
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Snapshot {
    pub sessions: Vec<SessionItem>,
    pub server_time: i64,
    pub accounts: Vec<AccountQuota>,
    pub raw: Value,
}
impl Snapshot {
    pub fn parse(origin: &str, data: &str) -> Result<Self, serde_json::Error> {
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |d| d.as_millis().min(i64::MAX as u128) as i64);
        Self::parse_at(origin, data, now)
    }
    pub fn parse_at(origin: &str, data: &str, now: i64) -> Result<Self, serde_json::Error> {
        Self::from_value(origin, root(data)?, now, 0)
    }
    fn from_value(
        origin: &str,
        raw: Value,
        now: i64,
        previous_server_time: i64,
    ) -> Result<Self, serde_json::Error> {
        let server_time = integer(&raw, "serverTime").unwrap_or(previous_server_time);
        let rooms: HashMap<Option<String>, Option<String>> = objects(&raw, "rooms")
            .map(|r| {
                (
                    string(r, "id"),
                    string(r, "path").or_else(|| string(r, "name")),
                )
            })
            .collect();
        let mut subs: HashMap<String, Vec<SubAgent>> = HashMap::new();
        for o in objects(&raw, "agents").filter(|v| {
            string(v, "kind").as_deref() == Some("sub")
                && string(v, "status").as_deref() == Some("working")
        }) {
            if let (Some(parent), Some(id)) = (string(o, "parentId"), string(o, "id")) {
                let activity = o
                    .get("activity")
                    .and_then(|v| string(v, "summary").or_else(|| string(v, "text")));
                let context = o.get("context");
                let context_tokens = context.and_then(context_tokens);
                subs.entry(parent).or_default().push(SubAgent {
                    name: string(o, "name").unwrap_or_else(|| id.clone()),
                    id,
                    avatar: Avatar::parse(o),
                    advisor: string(o, "role").as_deref() == Some("__advisor"),
                    activity,
                    role: string(o, "role"),
                    task: string(o, "title"),
                    model: string(o, "model"),
                    thinking: string(o, "thinking"),
                    context_tokens,
                    context_window: context.and_then(context_window),
                    context_parts: context.and_then(|v| ContextParts::parse(v, context_tokens?)),
                    status_since: integer(o, "statusSince")
                        .filter(|n| *n > 0)
                        .map(|n| local_time(n, server_time, now)),
                    started_at: integer(o, "startedAt")
                        .filter(|n| *n > 0)
                        .map(|n| local_time(n, server_time, now)),
                    stats: AgentStats::parse(o),
                    git_branch: string(o, "gitBranch"),
                    last_at: integer(o, "lastEventAt").or_else(|| integer(o, "lastAt")),
                    session_id: string(o, "sessionId"),
                });
            }
        }
        let sessions = objects(&raw, "agents")
            .filter(|v| {
                string(v, "kind").as_deref() == Some("main") && string(v, "parentId").is_none()
            })
            .filter_map(|o| {
                let mut item = SessionItem::parse(
                    origin,
                    o,
                    rooms.get(&string(o, "roomId")).cloned().flatten(),
                    server_time,
                    now,
                )?;
                if item.key.provider == "omp" {
                    item.resume_project = string(o, "cwd");
                    item.resume_project_required = true;
                }
                item.subagents = item
                    .agent_id
                    .as_ref()
                    .and_then(|id| subs.get(id))
                    .cloned()
                    .unwrap_or_default();
                Some(item.live_or_closed())
            })
            .collect();
        let accounts = objects(&raw, "accounts")
            .filter_map(AccountQuota::parse)
            .collect();
        Ok(Self {
            sessions,
            server_time,
            accounts,
            raw,
        })
    }
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RecentWindow {
    pub days: Option<u32>,
    pub step: Option<u8>,
    pub max_step: Option<u8>,
}

#[derive(Clone, Debug, Default)]
pub struct SessionCollection {
    pub recent: Vec<SessionItem>,
    pub recent_window: Option<RecentWindow>,
    pub open: Vec<SessionItem>,
    pub cast: Vec<Value>,
    pub server_time: i64,
    pub recent_stale: bool,
    /// Contas e cotas do último snapshot.
    pub accounts: Vec<AccountQuota>,
}
impl SessionCollection {
    pub fn parse_snapshot(
        &mut self,
        origin: &str,
        data: &str,
        now: i64,
    ) -> Result<Vec<SessionItem>, serde_json::Error> {
        let snapshot = Snapshot::from_value(origin, root(data)?, now, self.server_time)?;
        Ok(self.snapshot(snapshot))
    }
    pub fn set_recent(&mut self, origin: &str, data: &str) -> Result<(), serde_json::Error> {
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |d| d.as_millis().min(i64::MAX as u128) as i64);
        let value = root(data)?;
        let window = RecentWindow::deserialize(&value)?;
        self.recent = objects(&value, "sessions")
            .filter_map(|v| SessionItem::parse(origin, v, None, self.server_time, now))
            .collect();
        self.recent_window = Some(window);
        self.recent_stale = false;
        Ok(())
    }
    pub fn set_cast(&mut self, data: &str) -> Result<(), serde_json::Error> {
        self.cast = objects(&root(data)?, "members").cloned().collect();
        Ok(())
    }
    pub fn snapshot(&mut self, snapshot: Snapshot) -> Vec<SessionItem> {
        self.server_time = integer(&snapshot.raw, "serverTime").unwrap_or(self.server_time);
        self.accounts = snapshot.accounts;
        let previous = std::mem::replace(&mut self.open, snapshot.sessions);
        let (sessions, stale) =
            self.merge_sessions(if self.recent_stale { &[] } else { &previous });
        self.recent_stale |= stale;
        sessions
    }
    pub fn sessions(&self) -> Vec<SessionItem> {
        self.merge_sessions(&[]).0
    }
    fn merge_sessions(&self, previous: &[SessionItem]) -> (Vec<SessionItem>, bool) {
        let live: HashSet<_> = self.open.iter().map(|v| &v.key).collect();
        let historical: HashMap<_, _> = self.recent.iter().map(|v| (&v.key, v)).collect();
        let stale = previous
            .iter()
            .any(|item| !live.contains(&item.key) && !historical.contains_key(&item.key));
        let mut result: Vec<_> = self
            .open
            .iter()
            .map(|item| {
                let mut next = item.clone();
                if let Some(old) = historical.get(&item.key) {
                    next.project = next.project.or_else(|| old.project.clone());
                    next.resume_project = next.resume_project.or_else(|| old.resume_project().map(str::to_owned));
                    next.last_at = next.last_at.or(old.last_at);
                    if Some(&next.title) == next.character_name.as_ref() {
                        next.title = old.title.clone();
                    }
                }
                next
            })
            .collect();
        result.extend(
            self.recent
                .iter()
                .filter(|v| !live.contains(&v.key))
                .map(|item| {
                    let mut next = item.clone();
                    let owners: Vec<_> = self
                        .cast
                        .iter()
                        .filter(|v| {
                            matches!(item.key.provider.as_str(), "omp" | "zeroclaw")
                                && string(v, "provider").is_none_or(|p| p == item.key.provider)
                                && string(v, "account").is_none_or(|a| a == item.key.account)
                                && v.get("last")
                                    .and_then(Value::as_object)
                                    .is_some_and(|last| {
                                        last.values().any(|id| {
                                            id.to_string().trim_matches('"') == item.key.session_id
                                        })
                                    })
                        })
                        .collect();
                    let owner = if owners.len() == 1 {
                        owners.first().copied()
                    } else {
                        None
                    };
                    next.agent_id = None;
                    next.avatar = owner.and_then(Avatar::parse);
                    next.cast = owner.and_then(|v| string(v, "id"));
                    next.character_name = owner.and_then(|v| string(v, "name"));
                    next
                }),
        );
        (result, stale)
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct TerminalEntry {
    pub id: String,
    pub kind: String,
    pub text: String,
    pub title: Option<String>,
    pub tool_use_id: Option<String>,
    pub truncated: bool,
    pub at: Option<i64>,
}
impl TerminalEntry {
    pub fn parse(o: &Value) -> Option<Self> {
        let id = string(o, "id")?;
        let kind = string(o, "kind").unwrap_or_else(|| "unknown".into());
        let known = matches!(
            kind.as_str(),
            "user" | "assistant" | "thinking" | "advisor" | "tool" | "result" | "system"
        );
        let text = if known {
            ["text", "input", "detail"]
                .into_iter()
                .filter_map(|k| string(o, k))
                .collect::<Vec<_>>()
                .join("\n")
        } else {
            String::new()
        };
        Some(Self {
            id,
            kind: if known { kind } else { "unknown".into() },
            text,
            title: string(o, "title"),
            tool_use_id: string(o, "toolUseId"),
            truncated: flag(o, "truncated"),
            at: integer(o, "at").filter(|n| *n > 0),
        })
    }
    pub fn bytes(&self) -> usize {
        self.id.len()
            + self.kind.len()
            + self.text.len()
            + self.title.as_ref().map_or(0, String::len)
            + self.tool_use_id.as_ref().map_or(0, String::len)
    }
}
#[derive(Clone, Debug, Default)]
pub struct ConversationState {
    entries: VecDeque<TerminalEntry>,
    ids: HashSet<String>,
    bytes: usize,
    pub truncated: bool,
    pub reduced: bool,
}
impl ConversationState {
    pub const MAX_BYTES: usize = 8 * 1024 * 1024;
    fn validate(items: &[TerminalEntry]) -> Result<(), &'static str> {
        if items
            .iter()
            .try_fold(0usize, |n, e| n.checked_add(e.bytes()))
            .is_none_or(|n| n > Self::MAX_BYTES)
        {
            Err("event-too-large")
        } else {
            Ok(())
        }
    }
    pub fn snapshot(&self) -> impl Iterator<Item = &TerminalEntry> {
        self.entries.iter()
    }
    pub fn init(&mut self, items: Vec<TerminalEntry>, truncated: bool) -> Result<(), &'static str> {
        Self::validate(&items)?;
        self.entries.clear();
        self.ids.clear();
        self.bytes = 0;
        self.reduced = false;
        self.truncated = truncated;
        self.append(items)
    }
    pub fn append(&mut self, items: Vec<TerminalEntry>) -> Result<(), &'static str> {
        Self::validate(&items)?;
        for item in items {
            if !self.ids.insert(item.id.clone()) {
                continue;
            }
            self.bytes += item.bytes();
            self.entries.push_back(item);
            while self.entries.len() > 1000 || self.bytes > Self::MAX_BYTES {
                if let Some(old) = self.entries.pop_front() {
                    self.ids.remove(&old.id);
                    self.bytes -= old.bytes();
                    self.reduced = true;
                }
            }
        }
        Ok(())
    }
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ConversationInit {
    pub entries: Vec<TerminalEntry>,
    pub truncated: bool,
    pub after: Option<Value>,
    pub after_present: bool,
}
#[derive(Clone, Debug, PartialEq)]
pub enum ServerEvent {
    Snapshot(Snapshot),
    ConversationInit(ConversationInit),
    ConversationAppend(Vec<TerminalEntry>),
    Unknown { name: String, data: String },
}
impl ServerEvent {
    pub fn parse(origin: &str, event: &str, data: &str) -> Result<Self, serde_json::Error> {
        match event {
            "snapshot" => Ok(Self::Snapshot(Snapshot::parse(origin, data)?)),
            "init" => {
                let o = root(data)?;
                Ok(Self::ConversationInit(ConversationInit {
                    entries: objects(&o, "entries")
                        .filter_map(TerminalEntry::parse)
                        .collect(),
                    truncated: flag(&o, "truncated"),
                    after: o.get("after").cloned(),
                    after_present: o.get("after").is_some(),
                }))
            }
            "append" => {
                let values: Vec<Value> = serde_json::from_str(data)?;
                Ok(Self::ConversationAppend(
                    values
                        .iter()
                        .filter(|v| v.is_object())
                        .filter_map(TerminalEntry::parse)
                        .collect(),
                ))
            }
            _ => Ok(Self::Unknown {
                name: event.into(),
                data: data.into(),
            }),
        }
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum StreamEvent {
    Data {
        event_type: String,
        data: String,
        first_connection: bool,
    },
    Failure {
        status: Option<i32>,
        retry_after: Option<String>,
    },
    Connected,
    Reconnecting {
        delay: std::time::Duration,
    },
    Warn {
        status: Option<i32>,
    },
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Access {
    pub terminal: bool,
    pub messages: bool,
    pub message_session_guard: bool,
    pub permissions: bool,
}
impl Access {
    pub fn parse(o: &Value) -> Self {
        Self {
            terminal: flag(o, "terminal"),
            messages: flag(o, "messages"),
            message_session_guard: flag(o, "messageSessionGuard"),
            permissions: flag(o, "permissions"),
        }
    }
}

/// Flags informadas em `/api/access`, sem converter ausência em negação.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ServerAccess {
    pub reading: Option<bool>,
    messages: Option<bool>,
    message_guard: Option<bool>,
    pub permissions: Option<bool>,
    pub files: Option<bool>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MessagingAccess {
    NotReported,
    Blocked,
    GuardRequired,
    Allowed,
}

impl ServerAccess {
    pub fn parse(value: &Value) -> Option<Self> {
        let fields = value.as_object()?;
        let flag = |name| fields.get(name).and_then(Value::as_bool);
        Some(Self {
            reading: flag("terminal"),
            messages: flag("messages"),
            message_guard: flag("messageSessionGuard"),
            permissions: flag("permissions"),
            files: flag("files"),
        })
    }

    pub fn messaging_state(self) -> MessagingAccess {
        match (self.messages, self.message_guard) {
            (None, _) => MessagingAccess::NotReported,
            (Some(false), _) => MessagingAccess::Blocked,
            (Some(true), Some(true)) => MessagingAccess::Allowed,
            (Some(true), _) => MessagingAccess::GuardRequired,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AttachmentIdentity {
    pub modified_nanos: u128,
    pub device: u64,
    pub inode: u64,
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Attachment {
    pub uri: String,
    pub name: String,
    pub mime: String,
    pub size: Option<i64>,
    pub persistent: bool,
    #[serde(default)]
    pub identity: Option<AttachmentIdentity>,
}
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct MessageDraft {
    pub text: String,
    pub revision: i64,
    pub attachments: Vec<Attachment>,
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct MessageOperation {
    pub id: Option<String>,
    pub status: String,
    pub revision: i64,
    pub error: Option<String>,
}
impl Default for MessageOperation {
    fn default() -> Self {
        Self {
            id: None,
            status: "unknown".into(),
            revision: 0,
            error: None,
        }
    }
}
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct MessageLocalState {
    pub draft: MessageDraft,
    pub operation: Option<MessageOperation>,
    pub control: Option<MessageOperation>,
}
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct CachedConversation {
    pub entries: Vec<TerminalEntry>,
    pub truncated: bool,
    pub summaries: BTreeMap<String, String>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CommandResult {
    pub kind: String,
    pub status: String,
}
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ComposerState {
    pub key: Option<SessionKey>,
    pub draft: MessageDraft,
    pub operation: Option<MessageOperation>,
    pub control: Option<MessageOperation>,
    pub control_error: Option<String>,
    pub loading: bool,
    pub sending: bool,
    pub error: Option<String>,
    pub progress: Option<String>,
    pub unavailable: HashSet<String>,
    pub command_result: Option<CommandResult>,
}
impl ComposerState {
    pub fn needs_resend_confirmation(&self) -> bool {
        self.operation
            .as_ref()
            .is_some_and(|op| op.status == "unknown" && op.revision == self.draft.revision)
    }
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum SendMode {
    #[default]
    #[serde(rename = "aside")]
    Aside,
    #[serde(rename = "followUp")]
    FollowUp,
    #[serde(rename = "steer")]
    Steer,
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Connection {
    #[default]
    Connecting,
    Connected,
    Offline,
}
#[derive(Clone, Debug, PartialEq)]
pub struct ReadingState {
    pub sessions: Vec<SessionItem>,
    pub selected: Option<SessionItem>,
    pub entries: Vec<TerminalEntry>,
    pub truncated: bool,
    pub reduced: bool,
    pub terminal_allowed: bool,
    pub connection: String,
    pub error: Option<String>,
    pub messages_allowed: bool,
    pub message_guard: bool,
    pub permissions_allowed: bool,
    pub reading_error: Option<String>,
    pub unread: HashMap<SessionKey, usize>,
}
impl Default for ReadingState {
    fn default() -> Self {
        Self {
            sessions: Vec::new(),
            selected: None,
            entries: Vec::new(),
            truncated: false,
            reduced: false,
            terminal_allowed: false,
            connection: "connecting".into(),
            error: None,
            messages_allowed: false,
            message_guard: false,
            permissions_allowed: false,
            reading_error: None,
            unread: HashMap::new(),
        }
    }
}
impl ReadingState {
    pub fn stream_failure(&mut self, status: Option<i32>, conversation: bool) {
        let reason = match status {
            Some(-1) => "oversize",
            Some(403) => "forbidden",
            Some(404) => "missing",
            _ => "network",
        };
        if conversation {
            self.reading_error = Some(reason.into());
        } else {
            self.connection = "offline".into();
            self.error = Some(reason.into());
        }
    }
    pub fn conversation_connected(&mut self) {
        if self.reading_error.as_deref() == Some("network") {
            self.reading_error = None;
        }
    }
}
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct AgentWatch {
    pub status: Option<String>,
    pub permission_id: Option<String>,
}
#[derive(Clone, Debug, PartialEq)]
pub enum AgentEvent {
    Permission(SessionItem),
    NoticeWait(SessionItem, WaitKind, Option<String>, Option<String>),
    /// Sessão, duração e começo da resposta final.
    NoticeDone(SessionItem, Option<i64>, String),
    TerminalWait(SessionItem),
}
impl AgentEvent {
    pub fn session(&self) -> &SessionItem {
        match self {
            Self::Permission(session)
            | Self::NoticeWait(session, ..)
            | Self::NoticeDone(session, ..)
            | Self::TerminalWait(session) => session,
        }
    }

    pub fn is_wait(&self) -> bool {
        matches!(
            self,
            Self::Permission(_) | Self::NoticeWait(..) | Self::TerminalWait(_)
        )
    }

    pub fn permission_id(&self) -> Option<&str> {
        match self {
            Self::Permission(session) => session.permission_id.as_deref(),
            Self::NoticeWait(_, _, _, request_id) => request_id.as_deref(),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum WaitKind {
    Permission,
    Question,
    Terminal,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Notice {
    pub agent_id: Option<String>,
    pub kind: Option<String>,
    pub wait: Option<WaitKind>,
    pub reason: Option<String>,
    pub request_id: Option<String>,
    pub duration_ms: Option<i64>,
    #[serde(default)]
    pub interrupted: bool,
    pub excerpt: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AsideTurn {
    pub id: String,
    pub question: String,
    pub answer: String,
    pub status: String,
    pub error: Option<String>,
}
impl AsideTurn {
    pub fn running(&self) -> bool {
        matches!(self.status.as_str(), "queued" | "running")
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AsideTopic {
    pub id: String,
    pub created_at: i64,
    pub turns: Vec<AsideTurn>,
}
impl AsideTopic {
    pub fn parse(o: &Value) -> Option<Self> {
        Some(Self {
            id: string(o, "id")?,
            created_at: integer(o, "createdAt").unwrap_or(0),
            turns: objects(o, "turns")
                .filter_map(|t| {
                    Some(AsideTurn {
                        id: string(t, "id")?,
                        question: string(t, "question").unwrap_or_default(),
                        answer: string(t, "answer").unwrap_or_default(),
                        status: string(t, "status")?,
                        error: string(t, "error"),
                    })
                })
                .collect(),
        })
    }
}
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct AsideState {
    pub agent_id: Option<String>,
    pub topics: Vec<AsideTopic>,
    pub topic_id: Option<String>,
    pub fresh: bool,
    pub loading: bool,
    pub sending: bool,
    pub error: Option<String>,
}
impl AsideState {
    pub fn topic(&self) -> Option<&AsideTopic> {
        if self.fresh {
            None
        } else {
            self.topics
                .iter()
                .find(|t| Some(&t.id) == self.topic_id.as_ref())
                .or_else(|| self.topics.first())
        }
    }
    pub fn running(&self) -> bool {
        self.topics
            .iter()
            .any(|t| t.turns.iter().any(AsideTurn::running))
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PermissionOption {
    pub index: Option<i32>,
    pub label: String,
    pub description: Option<String>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PermissionQuestion {
    pub index: Option<i32>,
    pub header: Option<String>,
    pub question: String,
    pub multi_select: bool,
    pub no_other: bool,
    pub options: Vec<PermissionOption>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PermissionSuggestion {
    pub index: Option<i32>,
    pub rules: Vec<String>,
    pub destination: Option<String>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Permission {
    pub provider: String,
    pub expires_at: i64,
    pub tool: Option<String>,
    pub description: Option<String>,
    pub input: Option<String>,
    pub questions: Vec<PermissionQuestion>,
    pub suggestions: Vec<PermissionSuggestion>,
    pub raw: Value,
}
impl Permission {
    pub fn parse(o: &Value) -> Self {
        let index = |value: &Value| integer(value, "index").and_then(|n| i32::try_from(n).ok());
        Self {
            provider: string(o, "provider").unwrap_or_else(|| "claude".into()),
            expires_at: integer(o, "expiresAt").unwrap_or(0),
            tool: string(o, "tool"),
            description: string(o, "description"),
            input: o.get("input").map(|input| match input {
                Value::String(text) => text.clone(),
                value => value.to_string(),
            }),
            questions: objects(o, "questions")
                .map(|q| PermissionQuestion {
                    index: index(q),
                    header: string(q, "header"),
                    question: string(q, "question").unwrap_or_default(),
                    multi_select: flag(q, "multiSelect"),
                    no_other: q.get("noOther").and_then(Value::as_bool) == Some(true),
                    options: objects(q, "options")
                        .map(|p| PermissionOption {
                            index: index(p),
                            label: string(p, "label").unwrap_or_default(),
                            description: string(p, "description"),
                        })
                        .collect(),
                })
                .collect(),
            suggestions: objects(o, "suggestions")
                .map(|s| PermissionSuggestion {
                    index: index(s),
                    rules: s
                        .get("rules")
                        .and_then(Value::as_array)
                        .into_iter()
                        .flatten()
                        .filter_map(primitive)
                        .collect(),
                    destination: string(s, "destination"),
                })
                .collect(),
            raw: o.clone(),
        }
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CastChoice {
    pub id: String,
    pub name: String,
    pub avatar: Option<Avatar>,
    pub model: Option<String>,
}
impl CastChoice {
    pub fn parse(o: &Value) -> Option<Self> {
        if string(o, "kind").as_deref() != Some("main") {
            return None;
        }
        Some(Self {
            id: string(o, "id")?,
            name: string(o, "name")?,
            avatar: Avatar::parse(o),
            model: string(o, "model"),
        })
    }
}
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct CastJobs {
    pub available: bool,
    pub jobs: BTreeMap<String, String>,
}
impl CastJobs {
    pub fn parse(o: &Value) -> Self {
        Self {
            available: flag(o, "available"),
            jobs: objects(o, "jobs")
                .filter_map(|j| Some((string(j, "cast")?, string(j, "status")?)))
                .collect(),
        }
    }
}
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ModelRoles {
    pub roles: Option<BTreeMap<String, String>>,
    pub pending: bool,
    pub available: bool,
}
impl ModelRoles {
    pub fn parse(o: &Value) -> Self {
        Self {
            roles: o.get("roles").filter(|v| v.is_object()).map(|r| {
                EDITABLE_ROLES
                    .into_iter()
                    .filter_map(|k| Some((k.to_owned(), string(r, k)?)))
                    .collect()
            }),
            pending: o.get("pending") == Some(&Value::Bool(true)),
            available: o.get("available") == Some(&Value::Bool(true)),
        }
    }
}

pub const FIVE_HOURS_MS: i64 = 5 * 3_600_000;
pub const SEVEN_DAYS_MS: i64 = 7 * 86_400_000;
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UsageLimit {
    pub label: String,
    pub utilization: Option<f64>,
    pub resets_at: Option<i64>,
    pub exhausted: bool,
    /// Duração da janela em ms; `None` quando o servidor não informa.
    #[serde(default)]
    pub window_ms: Option<i64>,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct UsageGroup {
    pub provider: Option<String>,
    pub plan: Option<String>,
    pub limits: Vec<UsageLimit>,
    pub note: Option<String>,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AccountQuota {
    pub id: String,
    pub name: String,
    pub provider: String,
    pub plan: Option<String>,
    pub status: String,
    pub no_quota: bool,
    pub groups: Vec<UsageGroup>,
    pub fetched_at: Option<i64>,
}
impl AccountQuota {
    pub fn parse(a: &Value) -> Option<Self> {
        let id = string(a, "id")?;
        let usage = a.get("usage").filter(|v| v.is_object());
        let providers: Vec<_> = usage
            .into_iter()
            .flat_map(|u| objects(u, "ompProviders"))
            .collect();
        let groups = if providers.is_empty() {
            usage
                .and_then(|u| {
                    let limits = ["fiveHour", "sevenDay", "sevenDayOpus", "sevenDaySonnet"]
                        .into_iter()
                        .filter_map(|name| {
                            let w = u.get(name).filter(|v| v.is_object())?;
                            Some(UsageLimit {
                                label: name.into(),
                                utilization: string(w, "utilization").and_then(|n| n.parse().ok()),
                                resets_at: integer(w, "resetsAt"),
                                exhausted: false,
                                window_ms: Some(if name == "fiveHour" {
                                    FIVE_HOURS_MS
                                } else {
                                    SEVEN_DAYS_MS
                                }),
                            })
                        })
                        .collect::<Vec<_>>();
                    let note = string(u, "note");
                    if limits.is_empty() && note.is_none() {
                        None
                    } else {
                        Some(UsageGroup {
                            // Cota do tenant: janelas legadas com o provedor nomeado (`xlinx`).
                            provider: string(u, "ompProvider"),
                            plan: None,
                            limits,
                            note,
                        })
                    }
                })
                .into_iter()
                .collect()
        } else {
            providers
                .into_iter()
                .map(|p| UsageGroup {
                    provider: string(p, "provider"),
                    plan: string(p, "plan"),
                    limits: objects(p, "limits")
                        .filter_map(|l| {
                            Some(UsageLimit {
                                label: string(l, "label")?,
                                utilization: string(l, "utilization").and_then(|n| n.parse().ok()),
                                resets_at: integer(l, "resetsAt"),
                                exhausted: flag(l, "exhausted"),
                                window_ms: integer(l, "windowMs"),
                            })
                        })
                        .collect(),
                    note: string(p, "note"),
                })
                .collect()
        };
        Some(Self {
            name: string(a, "name").unwrap_or_else(|| id.clone()),
            id,
            provider: string(a, "provider").unwrap_or_else(|| "claude".into()),
            plan: string(a, "plan"),
            status: string(a, "usageStatus").unwrap_or_else(|| "disabled".into()),
            no_quota: usage.is_some_and(|u| flag(u, "noQuota")),
            groups,
            fetched_at: usage.and_then(|u| integer(u, "fetchedAt")),
        })
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct CastCatalog {
    pub runtime: Option<String>,
    pub models: Vec<CastModel>,
    pub default_model: Option<String>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CastModel {
    pub alias: String,
    pub model: String,
}
impl CastCatalog {
    pub fn parse(value: &Value) -> Self {
        Self {
            runtime: catalog_runtime(value).map(str::to_owned),
            models: objects(value, "models")
                .filter_map(|m| {
                    Some(CastModel {
                        alias: string(m, "alias")?,
                        model: string(m, "model")?,
                    })
                })
                .collect(),
            default_model: string(value, "defaultModel"),
        }
    }
}

/// O runtime vem do catálogo, nunca das sessões abertas ou do nome da conta.
pub fn catalog_runtime(value: &Value) -> Option<&str> {
    value
        .get("provider")
        .and_then(Value::as_str)
        .filter(|p| matches!(*p, "omp" | "zeroclaw"))
}
pub fn summary_available(summary_http: bool, roles: Option<&BTreeMap<String, String>>) -> bool {
    summary_http || roles.is_some_and(|roles| roles.contains_key("tiny"))
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ConversationWrite {
    pub origin: String,
    pub epoch: i64,
    pub sequence: i64,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EntryRow {
    pub entry: TerminalEntry,
    pub count: usize,
    pub tools: Vec<TerminalEntry>,
}
impl EntryRow {
    pub fn new(entry: TerminalEntry) -> Self {
        Self {
            entry,
            count: 1,
            tools: Vec::new(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn timestamps_accept_fractional_milliseconds_and_fallback() {
        let value = json!({"account":"a","sessionId":"s","firstAt":1000.75,"lastEventAt":"invalid","lastAt":"3000.99"});
        let summary = SessionSummary::parse(&value).unwrap();
        let item = SessionItem::parse("https://test", &value, None, 0, 0).unwrap();
        assert_eq!(
            (summary.first_at, summary.last_at),
            (Some(1000), Some(3000))
        );
        assert_eq!((item.started_at, item.last_at), (Some(1000), Some(3000)));
        assert_eq!(timestamp(&json!({"at":"NaN"}), "at"), None);
        assert_eq!(timestamp(&json!({"at":"9223372036854775808"}), "at"), None);
    }

    #[test]
    fn session_search_hits_default_to_claude_and_skip_hits_without_account() {
        let hits = parse_session_search(
            "https://test",
            r#"{"hits":[{"account":"a","sessionId":"s","provider":"omp","role":"user","snippet":"o relatório","count":2},{"account":"a","sessionId":"c"},{"sessionId":"x"}],"step":1}"#,
        )
        .unwrap();
        assert_eq!(
            hits.iter()
                .map(|h| (
                    h.key.provider.as_str(),
                    h.key.session_id.as_str(),
                    h.role.as_str(),
                    h.count
                ))
                .collect::<Vec<_>>(),
            [("omp", "s", "user", 2), ("claude", "c", "assistant", 1)]
        );
        assert_eq!(hits[0].snippet, "o relatório");
    }

    #[test]
    fn session_item_parses_next_message_predictions() {
        let value = json!({"account": "a", "sessionId": "s", "prediction": ["roda os testes", "faz o commit"]});
        let item = SessionItem::parse("https://test", &value, None, 0, 0).unwrap();
        assert_eq!(item.predictions, ["roda os testes", "faz o commit"]);
        let without = SessionItem::parse(
            "https://test",
            &json!({"account": "a", "sessionId": "s"}),
            None,
            0,
            0,
        )
        .unwrap();
        assert!(without.predictions.is_empty());
    }

    #[test]
    fn session_summary_parses_historical_details_without_fabricating_missing_values() {
        let value = json!({
            "account": "default", "sessionId": "session",
            "title": "Historical title", "project": "/project",
            "firstAt": 1000, "lastAt": 3000, "size": 16252928,
            "model": "gpt", "thinking": "high", "gitBranch": "trunk",
            "stats": {"toolCalls": "4", "tokensIn": 120000, "costUSD": 1.25, "linesRemoved": -1},
            "context": {"tokens": 12345},
            "tasks": [{"id": "1", "title": "Done", "status": "completed"}, {"id": "invalid"}]
        });
        let summary = SessionSummary::parse(&value).unwrap();
        assert_eq!(summary.title.as_deref(), Some("Historical title"));
        assert_eq!(summary.project.as_deref(), Some("/project"));
        assert_eq!(summary.model.as_deref(), Some("gpt"));
        assert_eq!(summary.thinking.as_deref(), Some("high"));
        assert_eq!(summary.git_branch.as_deref(), Some("trunk"));
        assert_eq!(summary.context_tokens, Some(12345));
        assert_eq!(summary.context_window, None);
        let stats = summary.stats.unwrap();
        assert_eq!((stats.tool_calls, stats.tokens_in), (Some(4), Some(120000)));
        assert_eq!((stats.cost_usd, stats.lines_removed), (Some(1.25), None));
        let tasks = summary.tasks.unwrap();
        assert_eq!(tasks.len(), 1);
        assert_eq!(tasks[0].status, TaskStatus::Completed);

        let recent = SessionItem::parse("https://test", &value, None, 100, 200).unwrap();
        assert_eq!(
            (summary.first_at, summary.last_at, summary.size),
            (Some(1000), Some(3000), Some(16252928))
        );
        assert_eq!(
            (recent.started_at, recent.last_at, recent.transcript_size),
            (summary.first_at, summary.last_at, summary.size)
        );
        assert!(SessionSummary::parse(&Value::Null).is_none());
        assert_eq!(
            SessionSummary::parse(&json!({})),
            Some(SessionSummary::default())
        );
    }

    #[test]
    fn session_tolerates_missing_or_non_array_tasks() {
        let mut agent = json!({"account":"test","sessionId":"session"});
        let parse = |agent: &Value| SessionItem::parse("https://test", agent, None, 0, 0).unwrap();
        assert!(parse(&agent).tasks.is_empty());
        for value in [Value::Null, json!({}), json!(true), json!("tasks")] {
            agent["tasks"] = value;
            assert!(parse(&agent).tasks.is_empty());
        }
    }

    #[test]
    fn session_keeps_valid_tasks_and_ignores_malformed_entries() {
        let agent = json!({
            "account":"test","sessionId":"session",
            "tasks":[
                null, [], true,
                {"title":"Sem id","status":"pending"},
                {"id":"sem-titulo","status":"pending"},
                {"id":"sem-estado","title":"Sem estado"},
                {"id":"desconhecido","title":"Desconhecido","status":"unknown"},
                {"id":25,"title":"Id inválido","status":"pending"},
                {"id":"titulo-objeto","title":{},"status":"pending"},
                {"id":"1","title":"Válida","status":"in_progress","activeForm":"Fazendo","phase":"Teste"},
                {"id":"2","title":"Ignora opcionais inválidos","status":"pending","activeForm":[],"phase":true}
            ]
        });
        let session = SessionItem::parse("https://test", &agent, None, 0, 0).unwrap();
        assert_eq!(
            session.tasks,
            [
                AgentTask {
                    id: "1".into(),
                    title: "Válida".into(),
                    status: TaskStatus::InProgress,
                    active_form: Some("Fazendo".into()),
                    phase: Some("Teste".into()),
                },
                AgentTask {
                    id: "2".into(),
                    title: "Ignora opcionais inválidos".into(),
                    status: TaskStatus::Pending,
                    active_form: None,
                    phase: None,
                },
            ]
        );
    }

    #[test]
    fn keys_avatars_permissions_and_roles_match_primitive_optionality() {
        let key = SessionKey::deserialize(
            r#"{"origin":"https://test","provider":"omp","account":1,"sessionId":false,"extra":0}"#,
        )
        .unwrap();
        assert_eq!(
            (key.account.as_str(), key.session_id.as_str()),
            ("1", "false")
        );
        assert_eq!(
            SessionKey::deserialize(&key.serialize().unwrap()).unwrap(),
            key
        );
        assert!(SessionKey::deserialize(r#"{"origin":"https://test"}"#).is_err());
        assert!(Avatar::parse(&json!({"seed":4294967296_i64,"look":"f"})).is_none());
        assert!(Avatar::parse(&json!({"seed":0,"look":"other"})).is_none());
        let avatar =
            Avatar::parse(&json!({"seed":"4294967295","look":"m","kind":"sub","parts":{"hair":1}}))
                .unwrap();
        assert_eq!((avatar.seed, avatar.kind.as_str()), (4294967295, "sub"));
        let permission = Permission::parse(
            &json!({"input":{"ignored":true},"questions":[{"index":2147483648_i64,"options":[{"index":"2"}],"multiSelect":"true"}]}),
        );
        assert_eq!(permission.provider, "claude");
        assert_eq!(permission.expires_at, 0);
        assert_eq!(permission.input.as_deref(), Some(r#"{"ignored":true}"#));
        assert!(permission.questions[0].index.is_none());
        assert_eq!(permission.questions[0].options[0].index, Some(2));
        assert!(permission.questions[0].multi_select);
        let roles = ModelRoles::parse(
            &json!({"available":true,"pending":"true","roles":{"task":123,"unknown":"ignored"}}),
        );
        assert!(roles.available && !roles.pending);
        assert_eq!(
            roles.roles.unwrap(),
            BTreeMap::from([("task".into(), "123".into())])
        );
    }

    #[test]
    fn quotas_prefer_provider_limits_and_preserve_window_defaults() {
        let account=AccountQuota::parse(&json!({"id":"a","usage":{"ompProviders":[{"provider":"p","limits":[{"label":"daily","utilization":"3.5","exhausted":true},{"utilization":8}]}],"fiveHour":{"utilization":99}}})).unwrap();
        assert_eq!(
            (
                account.name.as_str(),
                account.provider.as_str(),
                account.status.as_str()
            ),
            ("a", "claude", "disabled")
        );
        assert_eq!(account.groups[0].limits.len(), 1);
        assert_eq!(account.groups[0].limits[0].utilization, Some(3.5));
        assert!(account.groups[0].limits[0].exhausted);
        let account =
            AccountQuota::parse(&json!({"id":"b","usage":{"fiveHour":{},"noQuota":true}})).unwrap();
        assert!(account.no_quota);
        assert_eq!(account.groups[0].limits[0].label, "fiveHour");
        assert_eq!(account.groups[0].limits[0].utilization, None);
    }

    #[test]
    fn entries_join_known_fields_and_hide_unknown_payloads() {
        let entry = TerminalEntry::parse(
            &json!({"id":7,"kind":"tool","text":"a","input":false,"detail":"c","at":"12"}),
        )
        .unwrap();
        assert_eq!(
            (entry.id.as_str(), entry.text.as_str(), entry.at),
            ("7", "a\nfalse\nc", Some(12))
        );
        let unknown =
            TerminalEntry::parse(&json!({"id":"x","kind":"future","text":"hidden","at":0}))
                .unwrap();
        assert_eq!(
            (unknown.kind.as_str(), unknown.text.as_str(), unknown.at),
            ("unknown", "", None)
        );
        assert!(TerminalEntry::parse(&json!({"text":"no id"})).is_none());
    }
    #[test]
    fn binding_keeps_resume_cwd_across_snapshot_and_recent() {
        let mut collection = SessionCollection::default();
        let origin = "https://test";
        let snapshot = |cwd: &str| format!(r#"{{"rooms":[{{"id":"r","path":"/project"}}],"agents":[{{"id":"agent","kind":"main","provider":"omp","account":"a","sessionId":"abcde123-1234","status":"offline","roomId":"r",{cwd}"projectBinding":{{"state":"bound","root":"/project"}}}}]}}"#);
        let live = collection.parse_snapshot(origin, &snapshot(r#""cwd":"/cwd","#), 0).unwrap();
        assert_eq!(live[0].project.as_deref(), Some("/project"));
        assert_eq!(live[0].resume_project(), Some("/cwd"));
        collection.set_recent(origin, r#"{"sessions":[{"provider":"omp","account":"other","sessionId":"abcde123-1234","project":"/wrong"},{"provider":"omp","account":"a","sessionId":"abcde123-1234","project":"/cwd","projectBinding":{"state":"bound","root":"/project"}}]}"#).unwrap();
        let closed = collection.parse_snapshot(origin, &snapshot(""), 0).unwrap();
        assert_eq!(closed[0].resume_project(), Some("/cwd"));
        let recent = collection.parse_snapshot(origin, r#"{"agents":[]}"#, 0).unwrap();
        let item = recent.iter().find(|s| s.key.account == "a").unwrap();
        assert_eq!(item.project.as_deref(), Some("/project"));
        assert_eq!(item.resume_project(), Some("/cwd"));
        let mut missing = SessionCollection::default();
        let item = missing.parse_snapshot(origin, &snapshot(""), 0).unwrap().remove(0);
        assert_eq!(item.resume_project(), None);
        assert!(!crate::rules::composer::can_resume_cast(&item, Some("omp")));
        let legacy = r#"{"rooms":[{"id":"r","path":"/display"}],"agents":[{"id":"a","kind":"main","provider":"omp","account":"a","sessionId":"abcde123-1234","status":"offline","roomId":"r"}]}"#;
        let mut legacy_sessions = SessionCollection::default();
        let item = legacy_sessions.parse_snapshot(origin, legacy, 0).unwrap().remove(0);
        assert_eq!(item.resume_project(), None);
        legacy_sessions.set_recent("https://other", r#"{"sessions":[{"provider":"omp","account":"a","sessionId":"abcde123-1234","project":"/wrong"}]}"#).unwrap();
        assert_eq!(legacy_sessions.sessions()[0].resume_project(), None);
        let other = SessionItem::parse(origin, &json!({"provider":"zeroclaw","account":"a","sessionId":"s","cwd":"/cwd","projectBinding":{"state":"bound","root":"/other"}}), Some("/legacy".into()), 0, 0).unwrap();
        assert_eq!(other.project.as_deref(), Some("/legacy"));
        assert_eq!(other.resume_project(), Some("/legacy"));
    }

    #[test]
    fn non_zdr_models_are_replaced_when_hydrating_a_snapshot() {
        let raw = json!({"agents":[{
            "kind":"main","provider":"commandcode","account":"a","sessionId":"s",
            "models":["p/a","q/a"],"nonZdrModels":["p/a",7]
        }]});
        let mut snapshot = Snapshot::parse_at("https://test", &raw.to_string(), 0).unwrap();
        let item = &mut snapshot.sessions[0];
        assert_eq!(item.non_zdr_models, HashSet::from(["p/a".to_owned()]));
        ModelCatalog::parse(&json!({
            "version":"v2","models":["p/a","q/a"],"nonZdrModels":["q/a"]
        }))
        .unwrap()
        .apply(item);
        assert_eq!(item.non_zdr_models, HashSet::from(["q/a".to_owned()]));
        ModelCatalog::parse(&json!({"version":"v3","models":["p/a","q/a"]}))
            .unwrap()
            .apply(item);
        assert!(item.non_zdr_models.is_empty());
    }

    #[test]
    fn snapshot_filters_main_sessions_and_attaches_active_subagents() {
        let raw = json!({"serverTime":10000,"rooms":[{"id":"room","path":"/work"}],"agents":[
            {"id":"a","kind":"main","account":"default","sessionId":"s","roomId":"room","status":"offline","canMessage":true,"context":{"tokens":-1,"window":0},"models":["ok",7],"modelPrices":{"ok":{"input":0.15,"output":0.6},"bad":{"input":-1,"output":1},"str":{"input":"1","output":1}},"modelIntelligence":{"ok":54.6,"hi":101,"neg":-1,"str":"5","zero":0},"permission":{},"statusSince":9000},
            {"id":"b","kind":"sub","parentId":"a","status":"working","role":"__advisor","activity":{"description":"ignored","text":"work"}},
            {"id":"c","kind":"main","parentId":"a","account":"default","sessionId":"hidden"}]});
        let snapshot = Snapshot::parse_at("https://test", &raw.to_string(), 11500).unwrap();
        assert_eq!(snapshot.sessions.len(), 1);
        let item = &snapshot.sessions[0];
        assert_eq!(item.project.as_deref(), Some("/work"));
        assert!(item.agent_id.is_none() && !item.can_message && item.permission);
        assert_eq!(
            (item.context_tokens, item.context_window, item.status_since),
            (None, None, Some(11000))
        );
        assert_eq!(item.models, ["ok"]);
        assert_eq!(
            item.model_prices,
            BTreeMap::from([(
                "ok".to_owned(),
                ModelPrice {
                    input: 0.15,
                    output: 0.6
                }
            )])
        );
        assert_eq!(
            item.model_intelligence,
            BTreeMap::from([("ok".to_owned(), 55), ("zero".to_owned(), 0)])
        );
        assert!(item.subagents[0].advisor);
    }

    #[test]
    fn snapshot_parses_main_and_subagent_usage_and_start_times() {
        let raw = json!({"serverTime":10000,"agents":[
            {"id":"main","kind":"main","account":"default","sessionId":"parent","startedAt":5000,
             "gitBranch":"main","stats":{"tokensIn":120000,"tokensOut":520,"toolCalls":12,
             "costUSD":1.235,"linesAdded":12,"linesRemoved":3,"subagents":2}},
            {"id":"sub","kind":"sub","parentId":"main","status":"working","startedAt":9000,
             "gitBranch":"worktree","stats":{"tokensIn":70,"tokensOut":0,"toolCalls":1,"subagents":0}},
            {"id":"other","kind":"sub","parentId":"main","status":"working"}
        ]});
        let snapshot = Snapshot::parse_at("https://test", &raw.to_string(), 12000).unwrap();
        let parent = &snapshot.sessions[0];
        assert_eq!(parent.started_at, Some(7000));
        assert_eq!(parent.git_branch.as_deref(), Some("main"));
        assert_eq!(
            parent.stats,
            Some(AgentStats {
                tokens_in: Some(120000),
                tokens_out: Some(520),
                tool_calls: Some(12),
                cost_usd: Some(1.235),
                lines_added: Some(12),
                lines_removed: Some(3),
                subagents: Some(2),
            })
        );

        let sub = sub_session(parent, &parent.subagents[0]);
        assert_eq!(sub.started_at, Some(11000));
        assert_eq!(sub.git_branch.as_deref(), Some("worktree"));
        assert_eq!(
            sub.stats,
            Some(AgentStats {
                tokens_in: Some(70),
                tokens_out: Some(0),
                tool_calls: Some(1),
                subagents: Some(0),
                ..Default::default()
            })
        );

        let other = sub_session(parent, &parent.subagents[1]);
        assert_eq!(
            (other.stats, other.started_at, other.git_branch),
            (None, None, None)
        );
    }

    #[test]
    fn subagent_details_keep_actual_metadata_and_parent_link() {
        let raw = json!({"serverTime":10000,"agents":[
            {"id":"main","kind":"main","provider":"omp","account":"default","sessionId":"parent","model":"parent-model","context":{"tokens":999,"window":1000}},
            {"id":"sub","kind":"sub","parentId":"main","name":"Researcher","title":"Inspect logs","status":"working","role":"researcher","model":"provider/sub-model","thinking":"high","context":{"tokens":20,"window":100},"statusSince":9000,"lastEventAt":9500,"sessionId":"real-sub"}
        ]});
        let snapshot = Snapshot::parse_at("https://test", &raw.to_string(), 12000).unwrap();
        let parent = &snapshot.sessions[0];
        let sub = sub_session(parent, &parent.subagents[0]);
        assert_eq!(sub.parent_key.as_ref(), Some(&parent.key));
        assert_eq!(sub.server_session_id.as_deref(), Some("real-sub"));
        assert_eq!(sub.key.session_id, "parent/sub");
        assert_eq!(sub.role.as_deref(), Some("researcher"));
        assert_eq!(sub.task.as_deref(), Some("Inspect logs"));
        assert_eq!(sub.model.as_deref(), Some("provider/sub-model"));
        assert_eq!(sub.thinking.as_deref(), Some("high"));
        assert_eq!(
            (sub.context_tokens, sub.context_window),
            (Some(20), Some(100))
        );
        assert_eq!(sub.status_since, Some(11000));
        assert_eq!(sub.last_at, Some(9500));
        assert!(!sub.can_message);
        let missing = Snapshot::parse_at("https://test", r#"{"agents":[{"id":"main","kind":"main","account":"default","sessionId":"parent","model":"parent-model"},{"id":"sub","kind":"sub","parentId":"main","status":"working"}]}"#, 12000).unwrap();
        let parent = &missing.sessions[0];
        let sub = sub_session(parent, &parent.subagents[0]);
        assert!(
            sub.model.is_none() && sub.context_tokens.is_none() && sub.server_session_id.is_none()
        );
    }

    #[test]
    fn snapshot_parses_context_parts_and_preserves_legacy_totals() {
        let raw = json!({"agents":[
            {"id":"main","kind":"main","account":"default","sessionId":"parent",
             "context":{"tokens":15,"window":100,
                        "parts":{"system":5,"user":4,"assistant":3,"thinking":2,"tools":1}}},
            {"id":"sub","kind":"sub","parentId":"main","status":"working",
             "context":{"tokens":6,"window":100,
                        "parts":{"system":1,"user":0,"assistant":2,"thinking":0,"tools":3}}},
            {"id":"legacy","kind":"sub","parentId":"main","status":"working",
             "context":{"tokens":7,"window":100}},
            {"id":"invalid","kind":"sub","parentId":"main","status":"working",
             "context":{"tokens":5,"window":100,
                        "parts":{"system":1,"user":0,"assistant":2,"thinking":0,"tools":3}}}
        ]});
        let snapshot = Snapshot::parse_at("https://test", &raw.to_string(), 0).unwrap();
        let parent = &snapshot.sessions[0];
        assert_eq!(parent.context_parts.unwrap().values(), [5, 4, 3, 2, 1]);
        let sub = sub_session(parent, &parent.subagents[0]);
        assert_eq!(sub.context_parts.unwrap().values(), [1, 0, 2, 0, 3]);
        for (index, tokens) in [(1, 7), (2, 5)] {
            let sub = sub_session(parent, &parent.subagents[index]);
            assert_eq!(sub.context_parts, None);
            assert_eq!(
                (sub.context_tokens, sub.context_window),
                (Some(tokens), Some(100))
            );
        }
    }

    #[test]
    fn conversation_deduplicates_evicts_and_rejects_before_mutation() {
        let mut state = ConversationState::default();
        let entries = (0..1001)
            .map(|n| TerminalEntry {
                id: n.to_string(),
                kind: "user".into(),
                ..TerminalEntry::default()
            })
            .collect();
        state.init(entries, true).unwrap();
        assert_eq!(state.snapshot().count(), 1000);
        assert!(state.reduced && state.truncated);
        state
            .append(vec![TerminalEntry {
                id: "1000".into(),
                text: "duplicate".into(),
                ..TerminalEntry::default()
            }])
            .unwrap();
        assert_eq!(state.snapshot().count(), 1000);
        assert_eq!(
            state.init(
                vec![TerminalEntry {
                    text: "x".repeat(ConversationState::MAX_BYTES + 1),
                    ..TerminalEntry::default()
                }],
                false
            ),
            Err("event-too-large")
        );
        assert!(state.truncated);
    }
    #[test]
    fn parsers_preserve_missing_defaults_and_unknown_events() {
        let topic = AsideTopic::parse(
            &json!({"id":"t","turns":[{"id":"q","status":"queued"},{"id":"skip"}]}),
        )
        .unwrap();
        assert_eq!(topic.created_at, 0);
        assert_eq!(topic.turns.len(), 1);
        assert!(topic.turns[0].running());
        let event = ServerEvent::parse(
            "https://test",
            "init",
            r#"{"after":null,"entries":[false,{"id":"1"}]}"#,
        )
        .unwrap();
        assert!(matches!(
            event,
            ServerEvent::ConversationInit(ConversationInit {
                after_present: true,
                after: Some(Value::Null),
                ..
            })
        ));
        assert!(matches!(
            ServerEvent::parse("https://test", "future", "not json").unwrap(),
            ServerEvent::Unknown { .. }
        ));
    }
    #[test]
    fn recent_window_decodes_current_and_legacy_servers() {
        let mut collection = SessionCollection::default();
        collection
            .set_recent(
                "https://test",
                r#"{"sessions":[],"days":90,"limit":450,"step":3,"maxStep":4}"#,
            )
            .unwrap();
        assert_eq!(
            collection.recent_window,
            Some(RecentWindow {
                days: Some(90),
                step: Some(3),
                max_step: Some(4),
            })
        );
        collection
            .set_recent("https://test", r#"{"sessions":[],"days":7,"limit":150}"#)
            .unwrap();
        assert_eq!(
            collection.recent_window,
            Some(RecentWindow {
                days: Some(7),
                step: None,
                max_step: None,
            })
        );
    }

    #[test]
    fn historical_merge_restores_title_and_unique_cast_owner() {
        let mut collection = SessionCollection::default();
        collection.set_recent("https://test",r#"{"sessions":[{"provider":"omp","account":"a","sessionId":"s","title":"Conversation","project":"/work","lastAt":7}]}"#).unwrap();
        collection
            .set_cast(
                r#"{"members":[{"id":"cast","name":"Name","last":{"a":"s"},"seed":0,"look":"f"}]}"#,
            )
            .unwrap();
        let old = collection.sessions();
        assert_eq!(old[0].character_name.as_deref(), Some("Name"));
        let snapshot=Snapshot::parse_at("https://test",r#"{"agents":[{"id":"agent","kind":"main","provider":"omp","account":"a","sessionId":"s","name":"Name"}]}"#,0).unwrap();
        let merged = collection.snapshot(snapshot);
        assert_eq!(merged.len(), 1);
        assert_eq!(merged[0].title, "Conversation");
        assert_eq!(merged[0].last_at, Some(7));
    }
}
