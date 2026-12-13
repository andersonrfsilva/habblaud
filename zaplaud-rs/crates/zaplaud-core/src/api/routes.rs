use super::*;
use crate::model::{self, *};
use serde::Serialize;
use std::collections::BTreeMap;
use tokio::io::{AsyncRead, AsyncReadExt};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MessageReceipt {
    pub id: String,
    pub status: Option<String>,
    pub error: Option<String>,
}
impl MessageReceipt {
    fn parse(value: &Value, require_id: bool, require_status: bool) -> Result<Self, Error> {
        let id = model::string(value, "id");
        let status = model::string(value, "status");
        if require_id && id.is_none() {
            return Err(Error::InvalidResponse("id"));
        }
        if require_status && status.is_none() {
            return Err(Error::InvalidResponse("status"));
        }
        Ok(Self {
            id: id.unwrap_or_default(),
            status,
            error: model::string(value, "error"),
        })
    }
}
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SendMessage<'a> {
    pub agent_id: &'a str,
    pub text: &'a str,
    pub expected_session_id: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub deliver_as: Option<SendMode>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub attachments: Vec<String>,
}
#[derive(Clone, Debug, Serialize)]
#[serde(untagged)]
pub enum Control {
    Stop { stop: bool },
    Shake { command: String },
    Model { model: String },
    Thinking { thinking: String },
}
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ControlMessage<'a> {
    pub agent_id: &'a str,
    pub expected_session_id: &'a str,
    #[serde(flatten)]
    pub control: Control,
}
#[derive(Clone, Debug, Serialize)]
pub struct ResumeSession<'a> {
    pub room: &'a str,
    pub session: &'a str,
    pub account: &'a str,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CastSubmission {
    pub cast: Option<String>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CastMember {
    pub choice: CastChoice,
    pub account: Option<String>,
    pub last: BTreeMap<String, String>,
}
#[derive(Clone, Debug, Serialize)]
pub struct QuestionAnswer {
    pub question: i32,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub options: Vec<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub other: Option<String>,
}
#[derive(Clone, Debug, Serialize)]
#[serde(tag = "behavior", rename_all = "lowercase")]
pub enum PermissionDecision {
    Allow {
        #[serde(skip_serializing_if = "Option::is_none")]
        suggestion: Option<i32>,
    },
    Deny {
        #[serde(skip_serializing_if = "Option::is_none")]
        message: Option<String>,
        #[serde(skip_serializing_if = "std::ops::Not::not")]
        interrupt: bool,
    },
    Terminal,
    Answer {
        answers: Vec<QuestionAnswer>,
    },
}

pub fn encode_segment(value: &str) -> String {
    encode_name(value)
}
/// Mesmo conjunto literal de encodeAttachmentName do Kotlin.
pub fn encode_name(value: &str) -> String {
    use std::fmt::Write;
    let mut encoded = String::new();
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.!~*'()".contains(&byte) {
            encoded.push(char::from(byte));
        } else {
            let _ = write!(encoded, "%{byte:02X}");
        }
    }
    encoded
}

#[derive(Clone, Debug, PartialEq, Eq, serde::Deserialize)]
pub struct Skill {
    pub name: String,
    pub description: Option<String>,
}

pub fn valid_skill_name(name: &str) -> bool {
    name.encode_utf16().count() <= 160
        && name.split('/').count() <= 2
        && name.split('/').all(|part| {
            !matches!(part, "" | "." | "..")
                && part.chars().all(|ch| {
                    if ch.is_ascii() {
                        ch.is_ascii_alphanumeric() || matches!(ch, '_' | '.' | ':' | '-' | '~')
                    } else {
                        !ch.is_control() && !ch.is_whitespace()
                    }
                })
        })
}

#[derive(Default, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkillCatalog {
    session_id: String,
    pub skills: Vec<Skill>,
    #[serde(default)]
    pub commands: Vec<Skill>,
}

#[derive(Debug, serde::Deserialize)]
pub struct Completion {
    pub label: String,
    pub description: Option<String>,
    pub text: String,
}

#[derive(Debug, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Completions {
    session_id: String,
    pub items: Vec<Completion>,
    pub hint: Option<String>,
}

fn single_line(value: &str, max: usize) -> bool {
    !value.trim().is_empty() && value.encode_utf16().count() <= max
        && !value.contains(char::is_control) && !value.contains(['\u{2028}', '\u{2029}'])
}

impl HabblaudApi {
    pub async fn completions(&self, agent_id: &str, session_id: &str, slash: &str) -> Result<Completions, Error> {
        let Some((command, _)) = slash.split_once(' ') else {
            return Err(Error::InvalidResponse("completion query"));
        };
        if !command.starts_with('/') || command.len() == 1 || command.contains(char::is_whitespace)
            || !single_line(slash, 20_000)
        {
            return Err(Error::InvalidResponse("completion query"));
        }
        let body = json!({"agentId": agent_id, "expectedSessionId": session_id, "slash": slash});
        let raw = self.request("/api/messages/completions", Some(&body)).await?;
        let result: Completions = serde_json::from_str(&raw)?;
        let mut bytes = result.hint.as_deref().unwrap_or_default().len();
        if result.session_id != session_id || result.items.len() > 100
            || result.hint.as_ref().is_some_and(|s| !single_line(s, 512))
            || result.items.iter().any(|item| {
                bytes += item.text.len() + item.label.len() + item.description.as_deref().unwrap_or_default().len();
                bytes > 180 * 1024 || !single_line(&item.label, 512)
                    || item.description.as_ref().is_some_and(|s| !single_line(s, 512))
                    || !single_line(&item.text, 20_000)
                    || item.text.split(' ').next() != Some(command)
            })
        {
            return Err(Error::InvalidResponse("completions"));
        }
        Ok(result)
    }

    async fn json(&self, path: &str, body: Option<Value>) -> Result<Value, Error> {
        Ok(serde_json::from_str(
            &self.request(path, body.as_ref()).await?,
        )?)
    }
    pub async fn access(&self) -> Result<Access, Error> {
        Ok(Access::parse(&self.json("/api/access", None).await?))
    }
    pub async fn server_access(&self) -> Result<ServerAccess, Error> {
        ServerAccess::parse(&self.json("/api/access", None).await?)
            .ok_or(Error::InvalidResponse("acesso do servidor"))
    }
    pub async fn model_catalog(&self, agent_id: Option<&str>) -> Result<ModelCatalog, Error> {
        let path = agent_id.map_or_else(
            || "/api/model-catalog".to_owned(),
            |id| format!("/api/model-catalog?agent={}", encode_name(id)),
        );
        ModelCatalog::parse(&self.json(&path, None).await?)
            .ok_or(Error::InvalidResponse("model catalog"))
    }
    pub async fn skills(&self, agent_id: &str, session_id: &str) -> Result<SkillCatalog, Error> {
        let path = format!(
            "/api/skills?agent={}&expectedSessionId={}",
            encode_name(agent_id),
            encode_name(session_id)
        );
        let catalog: SkillCatalog = serde_json::from_str(&self.request(&path, None).await?)?;
        if catalog.session_id != session_id {
            return Err(Error::InvalidResponse("skill catalog session"));
        }
        let mut names = std::collections::HashSet::new();
        if catalog.skills.len() > 256
            || catalog.skills.iter().any(|skill| {
                !valid_skill_name(&skill.name)
                    || skill.description.as_ref().is_some_and(|text| {
                        text.encode_utf16().count() > 256 || text.contains(['\n', '\r', '\u{2028}', '\u{2029}'])
                    })
                    || !names.insert(&skill.name)
            })
        {
            return Err(Error::InvalidResponse("skill catalog"));
        }
        names.clear();
        if catalog.commands.len() > 512 || catalog.commands.iter().any(|entry| {
            let name = &entry.name;
            name.encode_utf16().count() > 160
                || name.split('/').any(|part| matches!(part, "" | "." | ".."))
                || name.contains(|c: char| c == '\\' || c.is_whitespace() || c.is_control())
                || !names.insert(name)
                || entry.description.as_ref().is_some_and(|text| {
                    text.trim().is_empty() || text.encode_utf16().count() > 256
                        || text.contains(char::is_control) || text.contains(['\u{2028}', '\u{2029}'])
                })
        }) {
            return Err(Error::InvalidResponse("command catalog"));
        }
        Ok(catalog)
    }
    pub async fn snapshot(&self) -> Result<Snapshot, Error> {
        Ok(Snapshot::parse(
            self.origin(),
            &self.request("/api/snapshot", None).await?,
        )?)
    }
    pub async fn recent_sessions_data(&self, step: u8) -> Result<String, Error> {
        let step = step.clamp(1, crate::rules::list::RECENT_MAX_STEP);
        if step == 1 {
            self.request("/api/sessions/recent", None).await
        } else {
            self.request(&format!("/api/sessions/recent?step={step}"), None)
                .await
        }
    }
    pub async fn recent_sessions(&self) -> Result<Vec<SessionItem>, Error> {
        let value = serde_json::from_str(&self.recent_sessions_data(1).await?)?;
        Ok(model::objects(&value, "sessions")
            .filter_map(|o| SessionItem::parse(self.origin(), o, None, 0, 0))
            .collect())
    }
    /// Busca nos prompts e respostas das sessões da janela de Recentes do degrau `step`.
    pub async fn search_sessions(
        &self,
        query: &str,
        step: u8,
    ) -> Result<Vec<SessionSearchHit>, Error> {
        let query: String = url::form_urlencoded::byte_serialize(query.as_bytes()).collect();
        let step = step.clamp(1, crate::rules::list::RECENT_MAX_STEP);
        let path = if step == 1 {
            format!("/api/sessions/search?q={query}")
        } else {
            format!("/api/sessions/search?q={query}&step={step}")
        };
        Ok(model::parse_session_search(
            self.origin(),
            &self.request(&path, None).await?,
        )?)
    }
    pub async fn session_summary(&self, key: &SessionKey) -> Result<SessionSummary, Error> {
        let path = format!(
            "/api/sessions/{}/{}/summary",
            encode_segment(&key.account),
            encode_segment(&key.session_id)
        );
        SessionSummary::parse(&self.json(&path, None).await?)
            .ok_or(Error::InvalidResponse("resumo da sessão"))
    }
    pub async fn cast(&self) -> Result<Vec<CastMember>, Error> {
        let value = self.json("/api/cast", None).await?;
        Ok(model::objects(&value, "members")
            .filter_map(|o| {
                Some(CastMember {
                    choice: CastChoice::parse(o)?,
                    account: model::string(o, "account"),
                    last: o
                        .get("last")
                        .and_then(Value::as_object)
                        .into_iter()
                        .flatten()
                        .filter_map(|(k, _)| Some((k.clone(), model::string(&o["last"], k)?)))
                        .collect(),
                })
            })
            .collect())
    }
    pub async fn cast_jobs(&self) -> Result<CastJobs, Error> {
        Ok(CastJobs::parse(&self.json("/api/cast/jobs", None).await?))
    }
    pub async fn roles(&self) -> Result<ModelRoles, Error> {
        Ok(ModelRoles::parse(
            &self.json("/api/cast/roles", None).await?,
        ))
    }
    pub async fn set_roles(&self, roles: &BTreeMap<String, String>) -> Result<(), Error> {
        self.request("/api/cast/roles", Some(&json!({"roles":roles})))
            .await
            .map(|_| ())
    }
    /// Retenção zero das sessões do Command Code que o Habblaud abre. `None` = a opção não existe para esta conexão
    /// (fonte desligada, sem a trava do elenco ou servidor antigo): a tela de Configurações a esconde.
    pub async fn commandcode_zdr(&self) -> Result<Option<bool>, Error> {
        commandcode_zdr_value(self.json(COMMANDCODE_ZDR_PATH, None).await)
    }
    /// Grava a retenção zero no servidor e devolve o valor que ele confirmou.
    pub async fn set_commandcode_zdr(&self, on: bool) -> Result<bool, Error> {
        let value = self
            .json(COMMANDCODE_ZDR_PATH, Some(commandcode_zdr_body(on)))
            .await?;
        Ok(value.get("zdr").and_then(Value::as_bool).unwrap_or(on))
    }
    /// Sessão fixada/favorita: o servidor guarda e avisa os outros aparelhos pelo evento `marks` do stream.
    /// Só o campo mandado muda lá (`None` fica como está): marcas simultâneas de dois aparelhos não se apagam.
    pub async fn set_marks(
        &self,
        key: &SessionKey,
        pinned: Option<bool>,
        favorite: Option<bool>,
    ) -> Result<(), Error> {
        let mut body =
            json!({"provider":key.provider,"account":key.account,"sessionId":key.session_id});
        if let Some(pinned) = pinned {
            body["pinned"] = pinned.into();
        }
        if let Some(favorite) = favorite {
            body["favorite"] = favorite.into();
        }
        self.request("/api/marks", Some(&body)).await.map(|_| ())
    }
    async fn submit_cast(&self, path: &str, body: Value) -> Result<CastSubmission, Error> {
        let value = self.json(path, Some(body)).await?;
        Ok(CastSubmission {
            cast: value.get("job").and_then(|job| model::string(job, "cast")),
        })
    }
    pub async fn cast_runtime(&self) -> Result<Option<String>, Error> {
        Ok(self.cast_catalog().await?.runtime)
    }
    pub async fn cast_catalog(&self) -> Result<model::CastCatalog, Error> {
        Ok(model::CastCatalog::parse(
            &self.json("/api/cast/models", None).await?,
        ))
    }
    pub async fn summary_http(&self) -> Result<bool, Error> {
        Ok(self.json("/api/health", None).await?.get("summaryHttp") == Some(&Value::Bool(true)))
    }
    pub async fn new_cast(
        &self,
        resume: Option<ResumeSession<'_>>,
        model: Option<&str>,
    ) -> Result<CastSubmission, Error> {
        let mut body = json!({});
        if let Some(resume) = resume {
            body["room"] = json!(resume.room);
            body["session"] = json!(resume.session);
            body["account"] = json!(resume.account);
        } else if let Some(model) = model {
            body["model"] = json!(model);
        }
        self.submit_cast("/api/cast/new", body).await
    }
    pub async fn new_commandcode_cast(&self, cast: Option<&str>) -> Result<CastSubmission, Error> {
        self.submit_cast("/api/cast/new", new_commandcode_cast_body(cast))
            .await
    }
    pub async fn start_cast(
        &self,
        cast_id: &str,
        resume: Option<ResumeSession<'_>>,
        model: Option<&str>,
    ) -> Result<CastSubmission, Error> {
        let mut body = json!({"mode":if resume.is_some() {"resume"} else {"new"}});
        if let Some(resume) = resume {
            body["room"] = json!(resume.room);
            body["session"] = json!(resume.session);
            body["account"] = json!(resume.account);
        } else if let Some(model) = model {
            body["model"] = json!(model);
        }
        self.submit_cast(
            &format!("/api/cast/{}/start", encode_segment(cast_id)),
            body,
        )
        .await
    }
    pub async fn dismiss_agent(&self, agent_id: &str) -> Result<CastSubmission, Error> {
        self.submit_cast(
            &format!("/api/agents/{}/dismiss", encode_segment(agent_id)),
            json!({}),
        )
        .await
    }
    pub async fn send_message(&self, message: &SendMessage<'_>) -> Result<MessageReceipt, Error> {
        MessageReceipt::parse(
            &self
                .json("/api/messages", Some(serde_json::to_value(message)?))
                .await?,
            true,
            true,
        )
    }
    pub async fn control_message(
        &self,
        message: &ControlMessage<'_>,
    ) -> Result<MessageReceipt, Error> {
        MessageReceipt::parse(
            &self
                .json(
                    "/api/messages/control",
                    Some(serde_json::to_value(message)?),
                )
                .await?,
            true,
            matches!(message.control, Control::Stop { .. }),
        )
    }
    pub async fn message_status(&self, id: &str) -> Result<MessageReceipt, Error> {
        MessageReceipt::parse(
            &self
                .json(&format!("/api/messages/{}", encode_segment(id)), None)
                .await?,
            false,
            true,
        )
    }
    /// A lista de permissões vem do snapshot; não existe GET /api/permissions no cliente Kotlin.
    pub async fn permissions(&self) -> Result<Vec<(SessionKey, String)>, Error> {
        Ok(self
            .snapshot()
            .await?
            .sessions
            .into_iter()
            .filter_map(|s| Some((s.key, s.permission_id?)))
            .collect())
    }
    pub async fn permission(&self, id: &str) -> Result<Permission, Error> {
        Ok(Permission::parse(
            &self
                .json(&format!("/api/permissions/{}", encode_segment(id)), None)
                .await?,
        ))
    }
    pub async fn decide_permission(
        &self,
        id: &str,
        decision: &PermissionDecision,
    ) -> Result<(), Error> {
        self.request(
            &format!("/api/permissions/{}/decision", encode_segment(id)),
            Some(&serde_json::to_value(decision)?),
        )
        .await
        .map(|_| ())
    }
    /// Envia o JSON já validado pelas regras puras, sem duplicar o validador da folha de permissão.
    pub async fn decide_permission_json(&self, id: &str, decision: &Value) -> Result<(), Error> {
        self.request(
            &format!("/api/permissions/{}/decision", encode_segment(id)),
            Some(decision),
        )
        .await
        .map(|_| ())
    }
    pub async fn asides(&self, agent_id: &str) -> Result<Vec<AsideTopic>, Error> {
        let value = self
            .json(
                &format!("/api/asides?agentId={}", encode_segment(agent_id)),
                None,
            )
            .await?;
        Ok(model::objects(&value, "topics")
            .filter_map(AsideTopic::parse)
            .collect())
    }
    /// Asides usam polling HTTP de 700 ms, não SSE; encerra após erro ou quando nenhum turno está ativo.
    pub fn aside_stream(
        &self,
        agent_id: &str,
    ) -> impl futures_util::Stream<Item = Result<Vec<AsideTopic>, Error>> + Send + 'static {
        let api = self.clone();
        let agent_id = agent_id.to_owned();
        futures_util::stream::unfold(
            (api, agent_id, false, false),
            |(api, agent_id, wait, ended)| async move {
                if ended {
                    return None;
                }
                if wait {
                    tokio::time::sleep(std::time::Duration::from_millis(700)).await;
                }
                let result = api.asides(&agent_id).await;
                let ended = result.as_ref().map_or(true, |topics| {
                    !topics
                        .iter()
                        .flat_map(|topic| &topic.turns)
                        .any(AsideTurn::running)
                });
                Some((result, (api, agent_id, true, ended)))
            },
        )
    }
    pub async fn ask_aside(
        &self,
        agent_id: &str,
        question: &str,
        topic_id: Option<&str>,
    ) -> Result<Option<AsideTopic>, Error> {
        let mut body = json!({"agentId":agent_id,"question":question.trim()});
        if let Some(id) = topic_id {
            body["topicId"] = json!(id);
        }
        let value = self.json("/api/asides", Some(body)).await?;
        Ok(value.get("topic").and_then(AsideTopic::parse))
    }
    pub async fn cancel_aside(&self, agent_id: &str, topic_id: &str) -> Result<(), Error> {
        self.request(
            &format!("/api/asides/{}/cancel", encode_segment(topic_id)),
            Some(&json!({"agentId":agent_id})),
        )
        .await
        .map(|_| ())
    }
    /// Preserva o corte UTF-16 Kotlin, inclusive um surrogate final isolado.
    pub async fn summary_utf16(&self, text: &[u16]) -> Result<String, Error> {
        use std::fmt::Write;
        let mut body = String::with_capacity(text.len() * 6 + 11);
        body.push_str("{\"text\":\"");
        for unit in text {
            let _ = write!(body, "\\u{unit:04x}");
        }
        body.push_str("\"}");
        let url = self.url("/api/summaries")?;
        let request = self
            .client
            .post(url.clone())
            .header(CONTENT_TYPE, "application/json; charset=utf-8")
            .body(body);
        let response = self.checked(self.send(request, &url, false).await?).await?;
        let value: Value = serde_json::from_slice(&self.bytes(response, MAX_EVENT_BYTES).await?)?;
        match value.get("summary") {
            Some(Value::String(text)) => Ok(text.clone()),
            Some(value @ (Value::Number(_) | Value::Bool(_) | Value::Null)) => {
                Ok(value.to_string())
            }
            _ => Err(Error::InvalidResponse("summary")),
        }
    }
    pub async fn summary(&self, text: &str) -> Result<String, Error> {
        let value = self
            .json("/api/summaries", Some(json!({"text":text})))
            .await?;
        match value.get("summary") {
            Some(Value::String(text)) => Ok(text.clone()),
            Some(value @ (Value::Number(_) | Value::Bool(_) | Value::Null)) => {
                Ok(value.to_string())
            }
            _ => Err(Error::InvalidResponse("summary")),
        }
    }
    /// Quotas e contexto são campos de snapshot, não rotas adicionais.
    pub async fn quotas(&self) -> Result<Vec<AccountQuota>, Error> {
        Ok(self.snapshot().await?.accounts)
    }
    pub async fn avatar_bytes(&self, avatar: &Avatar) -> Result<Option<Vec<u8>>, Error> {
        let mut url = self.url("/api/avatar.png")?;
        {
            let mut query = url.query_pairs_mut();
            query
                .append_pair("seed", &avatar.seed.to_string())
                .append_pair("look", &avatar.look)
                .append_pair("kind", &avatar.kind)
                .append_pair("scale", "3");
            if let Some(parts) = &avatar.parts {
                query.append_pair("parts", parts);
            }
        }
        self.avatar_path_bytes(&format!("{}?{}", url.path(), url.query().unwrap_or("")))
            .await
    }
    pub async fn avatar_path_bytes(&self, path: &str) -> Result<Option<Vec<u8>>, Error> {
        let url = self.url(path)?;
        let response = self.send(self.client.get(url.clone()), &url, true).await?;
        if !response.status().is_success()
            || !response
                .headers()
                .get(CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.split(';').next())
                .is_some_and(|v| v.trim().eq_ignore_ascii_case("image/png"))
        {
            return Ok(None);
        }
        match self.bytes(response, 1024 * 1024).await {
            Ok(bytes) => Ok(Some(bytes)),
            Err(Error::ResponseTooLarge) => Ok(None),
            Err(e) => Err(e),
        }
    }
    /// Fonte lida em blocos de 8192 bytes; nenhuma cópia integral do arquivo.
    pub async fn upload<R, F>(
        &self,
        name: &str,
        mime: &str,
        reader: R,
        size: Option<u64>,
        progress: F,
    ) -> Result<String, Error>
    where
        R: AsyncRead + Send + Unpin + 'static,
        F: FnMut(u64) + Send + 'static,
    {
        if size.is_some_and(|n| n == 0 || n > MAX_ATTACHMENT_SIZE as u64) {
            return Err(Error::InvalidResponse("tamanho do anexo"));
        }
        let stream = futures_util::stream::try_unfold(
            (reader, progress, 0_u64),
            move |(mut reader, mut progress, count)| async move {
                let mut bytes = vec![0; 8192];
                let read = reader.read(&mut bytes).await?;
                let next = count + read as u64;
                if next > MAX_ATTACHMENT_SIZE as u64 || size.is_some_and(|size| next > size) {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::InvalidData,
                        "anexo excede tamanho",
                    ));
                }
                if read == 0 {
                    if count == 0 || size.is_some_and(|size| count != size) {
                        return Err(std::io::Error::new(
                            std::io::ErrorKind::UnexpectedEof,
                            "tamanho do anexo mudou",
                        ));
                    }
                    return Ok(None);
                }
                // Hyper pode parar de pedir blocos ao atingir Content-Length: valide EOF antes do último bloco.
                if size == Some(next) && reader.read(&mut [0_u8; 1]).await? != 0 {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::InvalidData,
                        "tamanho do anexo mudou",
                    ));
                }
                bytes.truncate(read);
                progress(next);
                Ok(Some((bytes, (reader, progress, next))))
            },
        );
        let url = self.url("/api/messages/attachments")?;
        let mut request = self
            .client
            .post(url.clone())
            .header(CONTENT_TYPE, "application/octet-stream")
            .header("X-Habblaud-File-Name", encode_name(name))
            .header("X-Habblaud-File-Type", mime)
            .body(reqwest::Body::wrap_stream(stream));
        if let Some(size) = size {
            request = request.header(reqwest::header::CONTENT_LENGTH, size);
        }
        let response = self.checked(self.send(request, &url, false).await?).await?;
        let bytes = self.bytes(response, MAX_EVENT_BYTES).await?;
        model::string(&serde_json::from_slice(&bytes)?, "id").ok_or(Error::InvalidResponse("id"))
    }
}

const COMMANDCODE_ZDR_PATH: &str = "/api/cast/commandcode";

fn commandcode_zdr_body(on: bool) -> Value {
    json!({"zdr":on})
}

fn commandcode_zdr_value(result: Result<Value, Error>) -> Result<Option<bool>, Error> {
    match result {
        Ok(value) => Ok(value.get("zdr").and_then(Value::as_bool)),
        Err(Error::Api { status, .. }) if status != 401 => Ok(None),
        Err(error) => Err(error),
    }
}

fn new_commandcode_cast_body(cast: Option<&str>) -> Value {
    let mut body = json!({"runtime":"commandcode"});
    if let Some(cast) = cast.filter(|id| !id.is_empty()) {
        body["cast"] = json!(cast);
    }
    body
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_commandcode_cast_sends_only_runtime() {
        assert_eq!(
            new_commandcode_cast_body(None),
            json!({"runtime":"commandcode"})
        );
        assert_eq!(new_commandcode_cast_body(Some("")), json!({"runtime":"commandcode"}));
        assert_eq!(new_commandcode_cast_body(Some("contact")), json!({"runtime":"commandcode","cast":"contact"}));
    }

    #[test]
    fn commandcode_zdr_sends_only_the_choice() {
        assert_eq!(commandcode_zdr_body(true), json!({"zdr":true}));
        assert_eq!(commandcode_zdr_body(false), json!({"zdr":false}));
    }

    #[test]
    fn commandcode_zdr_is_hidden_unless_the_server_answers() {
        let api = |status| Error::Api {
            status,
            retry_after: None,
            code: None,
            attachments_expired: false,
            detail: "desligado".into(),
        };
        assert_eq!(
            commandcode_zdr_value(Ok(json!({"zdr":true}))).ok(),
            Some(Some(true))
        );
        assert_eq!(
            commandcode_zdr_value(Ok(json!({"zdr":false}))).ok(),
            Some(Some(false))
        );
        assert_eq!(commandcode_zdr_value(Err(api(404))).ok(), Some(None));
        assert_eq!(commandcode_zdr_value(Err(api(403))).ok(), Some(None));
        assert!(matches!(
            commandcode_zdr_value(Err(api(401))),
            Err(Error::Api { status: 401, .. })
        ));
    }
}
