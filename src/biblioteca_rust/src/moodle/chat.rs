use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashMap;

use crate::error::CoreError;
use crate::moodle::eventos::moodle_api;
use crate::moodle::login::get_moodle_token;

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatMember {
    pub id: i64,
    pub full_name: String,
    pub profile_image_url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatMessage {
    pub id: i64,
    pub user_id_from: i64,
    pub text: String,
    pub time_created: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatConversation {
    pub id: i64,
    pub name: String,
    pub conversation_type: i64,
    pub member_count: i64,
    pub is_read: bool,
    pub unread_count: i64,
    pub members: Vec<MoodleChatMember>,
    pub messages: Vec<MoodleChatMessage>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatData {
    pub user_id: i64,
    pub conversations: Vec<MoodleChatConversation>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatMessagesData {
    pub conversation_id: i64,
    pub members: Vec<MoodleChatMember>,
    pub messages: Vec<MoodleChatMessage>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatTeacher {
    pub id: i64,
    pub full_name: String,
    pub email: String,
    pub profile_image_url: String,
    pub courses: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatOpenData {
    pub conversation_id: i64,
    pub members: Vec<MoodleChatMember>,
    pub messages: Vec<MoodleChatMessage>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatSendResult {
    pub conversation_id: i64,
}

// A API do Moodle pode devolver alguns campos numéricos explicitamente como
// null (principalmente metadados de conversas/mensagens). `serde(default)` só
// cobre campos ausentes; este desserializador também trata o valor null como 0.
fn null_i64_as_zero<'de, D>(deserializer: D) -> Result<i64, D::Error>
where
    D: serde::Deserializer<'de>,
{
    Ok(Option::<i64>::deserialize(deserializer)?.unwrap_or_default())
}

fn null_string_as_empty<'de, D>(deserializer: D) -> Result<String, D::Error>
where
    D: serde::Deserializer<'de>,
{
    Ok(Option::<String>::deserialize(deserializer)?.unwrap_or_default())
}

#[derive(Debug, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
struct ApiMember {
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    id: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    fullname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    profileimageurl: String,
}

#[derive(Debug, Deserialize, Default)]
struct ApiMessage {
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    id: i64,
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    useridfrom: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    text: String,
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    timecreated: i64,
}

#[derive(Debug, Deserialize, Default)]
struct ApiConversation {
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    id: i64,
    #[serde(default)]
    name: Option<String>,
    #[serde(rename = "type", default, deserialize_with = "null_i64_as_zero")]
    conversation_type: i64,
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    membercount: i64,
    #[serde(default)]
    isread: bool,
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    unreadcount: i64,
    #[serde(default)]
    members: Vec<ApiMember>,
    #[serde(default)]
    messages: Vec<ApiMessage>,
}

#[derive(Debug, Deserialize, Default)]
struct ApiCourse {
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    id: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    fullname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    shortname: String,
}

#[derive(Debug, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
struct ApiEnrolledUser {
    #[serde(default, deserialize_with = "null_i64_as_zero")]
    id: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    fullname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    firstname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    lastname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    email: String,
    #[serde(default, deserialize_with = "null_string_as_empty")]
    profileimageurl: String,
    // Keep the complete role payload: Moodle versions and local plugins may
    // expose it as an array, object, or plain string.
    #[serde(default)]
    roles: Option<Value>,
}

fn api_error(value: &Value) -> Option<(String, String)> {
    let code = value
        .get("errorcode")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    let message = value
        .get("message")
        .or_else(|| value.get("error"))
        .and_then(Value::as_str)
        .unwrap_or("Erro retornado pelo Moodle")
        .to_string();
    if value.get("exception").is_some() || value.get("error").is_some() {
        Some((code, message))
    } else {
        None
    }
}

fn parse_api_result(raw: String) -> Result<Value, CoreError> {
    let value: Value = serde_json::from_str(&raw)?;
    if let Some((code, message)) = api_error(&value) {
        if code == "invalidtoken" || code == "accessexception" {
            return Err(CoreError::SessionExpired(message));
        }
        return Err(CoreError::Network(format!("Moodle ({code}): {message}")));
    }
    Ok(value)
}

fn api_value(token: &str, function: &str, params: Vec<(String, String)>) -> Result<Value, CoreError> {
    parse_api_result(moodle_api(token, function, params)?)
}

fn token_for(user: &str, pass: &str) -> Result<String, CoreError> {
    if user.trim().is_empty() || pass.is_empty() {
        return Err(CoreError::InvalidInput);
    }
    let data = get_moodle_token(user, pass)?;
    if !data.success {
        return Err(CoreError::SessionExpired(data.error_message));
    }
    data.token
        .filter(|token| !token.trim().is_empty())
        .ok_or_else(|| CoreError::SessionExpired("Token do Moodle indisponível".into()))
}

fn site_user_id(token: &str) -> Result<i64, CoreError> {
    let site = api_value(token, "core_webservice_get_site_info", vec![])?;
    site.get("userid")
        .and_then(Value::as_i64)
        .filter(|id| *id > 0)
        .ok_or_else(|| CoreError::SessionExpired("ID do usuário Moodle indisponível".into()))
}

fn map_member(member: ApiMember) -> MoodleChatMember {
    MoodleChatMember {
        id: member.id,
        full_name: member.fullname,
        profile_image_url: member.profileimageurl,
    }
}

fn map_message(message: ApiMessage) -> MoodleChatMessage {
    MoodleChatMessage {
        id: message.id,
        user_id_from: message.useridfrom,
        text: message.text,
        time_created: message.timecreated,
    }
}

fn map_conversation(conversation: ApiConversation) -> MoodleChatConversation {
    MoodleChatConversation {
        id: conversation.id,
        name: conversation.name.unwrap_or_default(),
        conversation_type: conversation.conversation_type,
        member_count: conversation.membercount,
        is_read: conversation.isread,
        unread_count: conversation.unreadcount,
        members: conversation.members.into_iter().map(map_member).collect(),
        messages: conversation.messages.into_iter().map(map_message).collect(),
    }
}

fn parse_conversation(value: Value) -> Result<MoodleChatConversation, CoreError> {
    let api: ApiConversation = serde_json::from_value(value)?;
    Ok(map_conversation(api))
}

fn fetch_conversations(
    token: &str,
    user_id: i64,
) -> Result<Vec<MoodleChatConversation>, CoreError> {
    let value = api_value(
        token,
        "core_message_get_conversations",
        vec![
            ("userid".into(), user_id.to_string()),
            ("limitfrom".into(), "0".into()),
            ("limitnum".into(), "100".into()),
        ],
    )?;
    let raw = value
        .get("conversations")
        .and_then(Value::as_array)
        .ok_or_else(|| CoreError::Parse("Lista de conversas ausente na resposta Moodle".into()))?;
    raw.iter()
        .cloned()
        .map(parse_conversation)
        .collect::<Result<Vec<_>, _>>()
        .map(|conversations| {
            conversations
                .into_iter()
                .filter(|conversation| conversation.id > 0)
                .collect()
        })
}

pub fn fetch_chats(user: &str, pass: &str) -> Result<MoodleChatData, CoreError> {
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let conversations = fetch_conversations(&token, user_id)?;
    Ok(MoodleChatData {
        user_id,
        conversations,
    })
}

pub fn fetch_chat_messages(
    user: &str,
    pass: &str,
    conversation_id: i64,
) -> Result<MoodleChatMessagesData, CoreError> {
    if conversation_id <= 0 {
        return Err(CoreError::InvalidInput);
    }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let value = api_value(
        &token,
        "core_message_get_conversation_messages",
        vec![
            ("currentuserid".into(), user_id.to_string()),
            ("convid".into(), conversation_id.to_string()),
            ("limitfrom".into(), "0".into()),
            ("limitnum".into(), "100".into()),
            ("newest".into(), "1".into()),
        ],
    )?;
    let payload: ApiConversation = serde_json::from_value(value)?;

    Ok(MoodleChatMessagesData {
        conversation_id: payload.id.max(conversation_id),
        members: payload.members.into_iter().map(map_member).collect(),
        messages: payload.messages.into_iter().map(map_message).collect(),
    })
}


/// Marca explicitamente uma conversa como lida. A separação é importante:
/// o Worker também consulta históricos para detectar mensagens novas, mas não
/// deve limpar o estado de não lidas antes que o usuário abra a conversa.
pub fn mark_chat_read(
    user: &str,
    pass: &str,
    conversation_id: i64,
) -> Result<(), CoreError> {
    if conversation_id <= 0 {
        return Err(CoreError::InvalidInput);
    }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let _ = api_value(
        &token,
        "core_message_mark_all_conversation_messages_as_read",
        vec![
            ("userid".into(), user_id.to_string()),
            ("conversationid".into(), conversation_id.to_string()),
        ],
    )?;
    Ok(())
}

fn get_conversation_between_users(
    token: &str,
    user_id: i64,
    other_user_id: i64,
) -> Result<Option<MoodleChatConversation>, CoreError> {
    let raw = moodle_api(
        token,
        "core_message_get_conversation_between_users",
        vec![
            ("userid".into(), user_id.to_string()),
            ("otheruserid".into(), other_user_id.to_string()),
            ("includecontactrequests".into(), "0".into()),
            ("includeprivacyinfo".into(), "0".into()),
            ("memberlimit".into(), "0".into()),
            ("memberoffset".into(), "0".into()),
            ("messagelimit".into(), "100".into()),
            ("messageoffset".into(), "0".into()),
            ("newestmessagesfirst".into(), "1".into()),
        ],
    )?;
    let value: Value = serde_json::from_str(&raw)?;
    if let Some((code, message)) = api_error(&value) {
        if code == "invalidtoken" || code == "accessexception" {
            return Err(CoreError::SessionExpired(message));
        }
        if code == "errorconversationdoesnotexist" {
            return Ok(None);
        }
        return Err(CoreError::Network(format!("Moodle ({code}): {message}")));
    }
    Ok(Some(parse_conversation(value)?))
}

pub fn open_chat_with_user(
    user: &str,
    pass: &str,
    recipient_id: i64,
) -> Result<MoodleChatOpenData, CoreError> {
    if recipient_id <= 0 {
        return Err(CoreError::InvalidInput);
    }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let conversation = get_conversation_between_users(&token, user_id, recipient_id)?;
    Ok(match conversation {
        Some(conversation) => MoodleChatOpenData {
            conversation_id: conversation.id,
            members: conversation.members,
            messages: conversation.messages,
        },
        None => MoodleChatOpenData {
            conversation_id: 0,
            members: Vec::new(),
            messages: Vec::new(),
        },
    })
}

fn conversation_id_from_instant_response(value: &Value) -> Option<i64> {
    value
        .as_array()?
        .iter()
        .find_map(|item| item.get("conversationid").and_then(Value::as_i64))
        .filter(|id| *id > 0)
}

fn check_instant_send_response(value: &Value) -> Result<(), CoreError> {
    let Some(items) = value.as_array() else {
        return Err(CoreError::Parse("Resposta inválida ao enviar mensagem".into()));
    };
    if let Some(error) = items.iter().find_map(|item| {
        item.get("errormessage")
            .and_then(Value::as_str)
            .filter(|s| !s.trim().is_empty())
    }) {
        return Err(CoreError::Network(format!("Moodle: {error}")));
    }
    if items.is_empty() {
        return Err(CoreError::Network("O Moodle não confirmou o envio da mensagem".into()));
    }
    Ok(())
}

pub fn send_chat_message(
    user: &str,
    pass: &str,
    conversation_id: i64,
    recipient_id: i64,
    text: &str,
) -> Result<MoodleChatSendResult, CoreError> {
    let message = text.trim();
    if message.is_empty() || message.len() > 4000 {
        return Err(CoreError::InvalidInput);
    }
    if conversation_id <= 0 && recipient_id <= 0 {
        return Err(CoreError::InvalidInput);
    }

    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;

    if conversation_id > 0 {
        let _ = api_value(
            &token,
            "core_message_send_messages_to_conversation",
            vec![
                ("conversationid".into(), conversation_id.to_string()),
                ("messages[0][text]".into(), message.to_string()),
                ("messages[0][textformat]".into(), "0".into()),
            ],
        )?;
        return Ok(MoodleChatSendResult { conversation_id });
    }

    let response = api_value(
        &token,
        "core_message_send_instant_messages",
        vec![
            ("messages[0][touserid]".into(), recipient_id.to_string()),
            ("messages[0][text]".into(), message.to_string()),
            ("messages[0][textformat]".into(), "0".into()),
        ],
    )?;
    check_instant_send_response(&response)?;

    // A resposta do Moodle já pode incluir o ID da conversa recém-criada.
    if let Some(conversation_id) = conversation_id_from_instant_response(&response) {
        return Ok(MoodleChatSendResult { conversation_id });
    }

    // Fallback para instalações que não retornem a conversa diretamente.
    if let Some(conversation) = get_conversation_between_users(&token, user_id, recipient_id)? {
        return Ok(MoodleChatSendResult {
            conversation_id: conversation.id,
        });
    }

    let conversations = fetch_conversations(&token, user_id)?;
    let id = conversations
        .iter()
        .find(|conversation| {
            conversation.conversation_type == 1
                && conversation.members.iter().any(|member| member.id == recipient_id)
        })
        .map(|conversation| conversation.id)
        .ok_or_else(|| CoreError::Parse("Mensagem enviada, mas a conversa não foi localizada".into()))?;
    Ok(MoodleChatSendResult { conversation_id: id })
}

fn role_labels(value: Option<&Value>) -> Vec<String> {
    fn collect(value: &Value, output: &mut Vec<String>) {
        match value {
            Value::String(label) if !label.trim().is_empty() => {
                output.push(label.trim().to_lowercase());
            }
            Value::Array(items) => {
                for item in items {
                    collect(item, output);
                }
            }
            Value::Object(fields) => {
                // `roles` is already a role-only subtree, so inspect nested
                // values too (some Moodle plugins wrap role metadata).
                for item in fields.values() {
                    collect(item, output);
                }
            }
            _ => {}
        }
    }

    let mut labels = Vec::new();
    if let Some(value) = value.filter(|value| !value.is_null()) {
        collect(value, &mut labels);
    }
    labels.sort();
    labels.dedup();
    labels
}

fn is_teacher(roles: Option<&Value>) -> bool {
    role_labels(roles).iter().any(|label| {
        let normalized: String = label
            .chars()
            .filter(|character| character.is_alphanumeric())
            .collect();

        normalized.contains("prof")
            || normalized.contains("docent")
            || normalized.contains("teacher")
            || normalized.contains("instructor")
            || normalized.contains("instrutor")
            || normalized.contains("lecturer")
            || normalized.contains("tutor")
    })
}

pub fn fetch_chat_teachers(user: &str, pass: &str) -> Result<Vec<MoodleChatTeacher>, CoreError> {
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let courses_json = api_value(
        &token,
        "core_enrol_get_users_courses",
        vec![
            ("userid".into(), user_id.to_string()),
            ("returnusercount".into(), "0".into()),
        ],
    )?;
    let courses: Vec<ApiCourse> = serde_json::from_value(courses_json)?;
    let mut teachers: HashMap<i64, MoodleChatTeacher> = HashMap::new();
    let mut first_error: Option<CoreError> = None;
    let course_count = courses.len();
    let mut participant_count = 0usize;
    let mut participants_with_roles = 0usize;
    let mut reported_role_labels = std::collections::BTreeSet::new();

    for course in courses {
        if course.id <= 0 {
            continue;
        }
        // Request `roles` explicitly so teacher filtering does not depend on
        // the server's default user-field projection. The Moodle REST endpoint
        // accepts userfields as options[0][name]/options[0][value].
        let requested_fields = "id,firstname,lastname,fullname,email,profileimageurl,roles";
        let mut params = vec![("courseid".into(), course.id.to_string())];
        params.push(("options[0][name]".into(), "userfields".into()));
        params.push(("options[0][value]".into(), requested_fields.into()));

        // Older/custom Moodle installations may not populate `roles` when a
        // userfields projection is supplied. In that case, retry once using
        // the endpoint's default field selection before concluding that role
        // metadata is unavailable. The fallback also handles installations
        // that reject the explicit projection for compatibility reasons.
        let users_json = match api_value(&token, "core_enrol_get_enrolled_users", params) {
            Ok(value) => value,
            Err(explicit_error) => match api_value(
                &token,
                "core_enrol_get_enrolled_users",
                vec![("courseid".into(), course.id.to_string())],
            ) {
                Ok(value) => value,
                Err(_) => {
                    if first_error.is_none() {
                        first_error = Some(explicit_error);
                    }
                    continue;
                }
            },
        };
        let mut users: Vec<ApiEnrolledUser> = serde_json::from_value(users_json)?;

        if !users.is_empty()
            && users
                .iter()
                .all(|participant| role_labels(participant.roles.as_ref()).is_empty())
        {
            if let Ok(fallback_json) = api_value(
                &token,
                "core_enrol_get_enrolled_users",
                vec![("courseid".into(), course.id.to_string())],
            ) {
                if let Ok(fallback_users) =
                    serde_json::from_value::<Vec<ApiEnrolledUser>>(fallback_json)
                {
                    let fallback_has_roles = fallback_users
                        .iter()
                        .any(|participant| !role_labels(participant.roles.as_ref()).is_empty());
                    if fallback_has_roles {
                        users = fallback_users;
                    }
                }
            }
        }
        participant_count += users.len();
        participants_with_roles += users
            .iter()
            .filter(|participant| {
                participant
                    .roles
                    .as_ref()
                    .map(|roles| !roles.is_null() && !role_labels(Some(roles)).is_empty())
                    .unwrap_or(false)
            })
            .count();

        for enrolled in users {
            let labels = role_labels(enrolled.roles.as_ref());
            reported_role_labels.extend(labels);
            if enrolled.id <= 0
                || enrolled.id == user_id
                || !is_teacher(enrolled.roles.as_ref())
            {
                continue;
            }
            let name = if !enrolled.fullname.trim().is_empty() {
                enrolled.fullname.trim().to_string()
            } else {
                format!("{} {}", enrolled.firstname.trim(), enrolled.lastname.trim())
                    .trim()
                    .to_string()
            };
            if name.is_empty() {
                continue;
            }
            let course_label = if !course.shortname.trim().is_empty() {
                format!("{} — {}", course.shortname.trim(), course.fullname.trim())
            } else {
                course.fullname.trim().to_string()
            };
            let entry = teachers.entry(enrolled.id).or_insert_with(|| MoodleChatTeacher {
                id: enrolled.id,
                full_name: name,
                email: enrolled.email,
                profile_image_url: enrolled.profileimageurl,
                courses: Vec::new(),
            });
            if !course_label.is_empty() && !entry.courses.contains(&course_label) {
                entry.courses.push(course_label);
            }
        }
    }

    if teachers.is_empty() {
        if let Some(error) = first_error {
            return Err(error);
        }
        if course_count == 0 {
            return Err(CoreError::Parse(
                "O Moodle não retornou nenhuma disciplina acessível para este usuário. Verifique se a conta está matriculada nas disciplinas e se o serviço Moodle Mobile permite consultar core_enrol_get_users_courses.".into(),
            ));
        }
        if participant_count == 0 {
            return Err(CoreError::Parse(format!(
                "O Moodle encontrou {course_count} disciplinas, mas retornou 0 participantes. Em cursos com grupos separados, o Moodle pode ocultar todos os participantes quando o usuário não pertence a um grupo visível. Verifique moodle/course:viewparticipants e, quando aplicável, moodle/site:accessallgroups ou a associação do aluno a um grupo."
            )));
        }
        if participant_count > 0 && participants_with_roles == 0 {
            return Err(CoreError::Parse(
                "O Moodle retornou participantes, mas não enviou os papéis (roles) das disciplinas. Sem esse campo não é possível distinguir professores de alunos. Verifique as permissões de visualização dos papéis no serviço Moodle Mobile.".into(),
            ));
        }
        if participant_count > 0 {
            let roles = reported_role_labels.into_iter().take(12).collect::<Vec<_>>();
            let summary = if roles.is_empty() {
                "nenhum papel informado".to_string()
            } else {
                roles.join(", ")
            };
            return Err(CoreError::Parse(format!(
                "O Moodle retornou {participant_count} participantes, mas nenhum papel pôde ser identificado como professor. Papéis recebidos: {summary}."
            )));
        }
    }

    let mut result: Vec<MoodleChatTeacher> = teachers.into_values().collect();
    result.sort_by(|a, b| a.full_name.to_lowercase().cmp(&b.full_name.to_lowercase()));
    Ok(result)
}


#[cfg(test)]
mod tests {
    use super::{is_teacher, role_labels, ApiConversation, ApiCourse, ApiEnrolledUser};
    use serde_json::json;

    #[test]
    fn nullable_moodle_conversation_numbers_are_treated_as_zero() {
        let conversation: ApiConversation = serde_json::from_str(
            r#"{
                "id": 42,
                "type": null,
                "membercount": null,
                "unreadcount": null,
                "members": [{"id": null, "fullname": "Professor"}],
                "messages": [{
                    "id": null,
                    "useridfrom": null,
                    "timecreated": null,
                    "text": "Olá"
                }]
            }"#,
        )
        .expect("campos numéricos null devem ser aceitos");

        assert_eq!(conversation.id, 42);
        assert_eq!(conversation.conversation_type, 0);
        assert_eq!(conversation.membercount, 0);
        assert_eq!(conversation.unreadcount, 0);
        assert_eq!(conversation.members[0].id, 0);
        assert_eq!(conversation.messages[0].id, 0);
        assert_eq!(conversation.messages[0].useridfrom, 0);
        assert_eq!(conversation.messages[0].timecreated, 0);
    }

    #[test]
    fn nullable_course_and_enrolled_user_ids_are_treated_as_zero() {
        let course: ApiCourse = serde_json::from_str(r#"{"id":null}"#)
            .expect("ID de curso null deve ser aceito");
        let user: ApiEnrolledUser = serde_json::from_str(r#"{"id":null}"#)
            .expect("ID de participante null deve ser aceito");

        assert_eq!(course.id, 0);
        assert_eq!(user.id, 0);
    }

    #[test]
    fn nullable_enrolled_user_text_fields_are_treated_as_empty() {
        let user: ApiEnrolledUser = serde_json::from_str(
            r#"{"id":12,"fullname":null,"firstname":null,"lastname":null,"email":null,"profileimageurl":null}"#,
        )
        .expect("campos textuais null devem ser aceitos");
        assert_eq!(user.fullname, "");
        assert_eq!(user.firstname, "");
        assert_eq!(user.lastname, "");
        assert_eq!(user.email, "");
        assert_eq!(user.profileimageurl, "");
    }

    #[test]
    fn recognizes_standard_and_localized_teacher_roles() {
        let roles = json!([
            {"shortname": "editingteacher", "name": "Professor editor"}
        ]);
        assert!(is_teacher(Some(&roles)));

        let localized_roles = json!({"assignedroles": [{"name": "Docente"}]});
        assert!(is_teacher(Some(&localized_roles)));

        let tutor_roles = json!("Tutor da disciplina");
        assert!(is_teacher(Some(&tutor_roles)));

        let abbreviated_role = json!([{"shortname": "prof", "name": "Docente"}]);
        assert!(is_teacher(Some(&abbreviated_role)));

        let student_roles = json!([{"shortname": "student", "name": "Estudante"}]);
        assert!(!is_teacher(Some(&student_roles)));
        assert!(!is_teacher(None));
        assert_eq!(role_labels(Some(&roles)).len(), 2);
    }

    #[test]
    fn enrolled_user_roles_can_be_read_from_moodle_payload() {
        let user: ApiEnrolledUser = serde_json::from_value(json!({
            "id": 12,
            "fullname": "Professora Exemplo",
            "roles": [{"shortname": "teacher", "name": "Professor"}]
        }))
        .expect("participante com papéis válidos deve ser desserializado");
        assert!(is_teacher(user.roles.as_ref()));
    }
}
