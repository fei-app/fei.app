use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashMap;

use crate::error::CoreError;
use crate::moodle::eventos::moodle_api;
use crate::moodle::login::get_moodle_token;

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatMember { pub id: i64, pub full_name: String, pub profile_image_url: String }

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatMessage {
    pub id: i64, pub user_id_from: i64, pub text: String, pub time_created: i64, pub time_read: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatConversation {
    pub id: i64, pub name: String, pub conversation_type: i64, pub member_count: i64,
    pub is_read: bool, pub unread_count: i64,
    pub members: Vec<MoodleChatMember>, pub messages: Vec<MoodleChatMessage>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatData { pub user_id: i64, pub conversations: Vec<MoodleChatConversation> }

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatMessagesData {
    pub conversation_id: i64, pub members: Vec<MoodleChatMember>, pub messages: Vec<MoodleChatMessage>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatTeacher {
    pub id: i64, pub full_name: String, pub email: String,
    pub profile_image_url: String, pub courses: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatOpenData {
    pub conversation_id: i64, pub members: Vec<MoodleChatMember>, pub messages: Vec<MoodleChatMessage>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MoodleChatSendResult { pub conversation_id: i64 }

fn null_i64_as_zero<'de, D>(d: D) -> Result<i64, D::Error>
where D: serde::Deserializer<'de> { Ok(Option::<i64>::deserialize(d)?.unwrap_or_default()) }

fn null_string_as_empty<'de, D>(d: D) -> Result<String, D::Error>
where D: serde::Deserializer<'de> { Ok(Option::<String>::deserialize(d)?.unwrap_or_default()) }

#[derive(Debug, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
struct ApiMember {
    #[serde(default, deserialize_with = "null_i64_as_zero")] id: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")] fullname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")] profileimageurl: String,
}

#[derive(Debug, Deserialize, Default)]
struct ApiMessage {
    #[serde(default, deserialize_with = "null_i64_as_zero")] id: i64,
    #[serde(default, deserialize_with = "null_i64_as_zero")] useridfrom: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")] text: String,
    #[serde(default, deserialize_with = "null_i64_as_zero")] timecreated: i64,
    #[serde(default, deserialize_with = "null_i64_as_zero")] timeread: i64,
}

#[derive(Debug, Deserialize, Default)]
struct ApiConversation {
    #[serde(default, deserialize_with = "null_i64_as_zero")] id: i64,
    #[serde(default)] name: Option<String>,
    #[serde(rename = "type", default, deserialize_with = "null_i64_as_zero")] conversation_type: i64,
    #[serde(default, deserialize_with = "null_i64_as_zero")] membercount: i64,
    #[serde(default)] isread: bool,
    #[serde(default, deserialize_with = "null_i64_as_zero")] unreadcount: i64,
    #[serde(default)] members: Vec<ApiMember>,
    #[serde(default)] messages: Vec<ApiMessage>,
}

#[derive(Debug, Deserialize, Default)]
struct ApiCourse {
    #[serde(default, deserialize_with = "null_i64_as_zero")] id: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")] fullname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")] shortname: String,
}

#[derive(Debug, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
struct ApiEnrolledUser {
    #[serde(default, deserialize_with = "null_i64_as_zero")] id: i64,
    #[serde(default, deserialize_with = "null_string_as_empty")] fullname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")] firstname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")] lastname: String,
    #[serde(default, deserialize_with = "null_string_as_empty")] email: String,
    #[serde(default, deserialize_with = "null_string_as_empty")] profileimageurl: String,
    #[serde(default)] roles: Option<Value>,
}

fn api_error(value: &Value) -> Option<(String, String)> {
    let code = value.get("errorcode").and_then(Value::as_str).unwrap_or_default().to_string();
    let message = value.get("message").or_else(|| value.get("error"))
    .and_then(Value::as_str).unwrap_or("Erro retornado pelo Moodle").to_string();
    if value.get("exception").is_some() || value.get("error").is_some() { Some((code, message)) } else { None }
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

/// Igual a api_value, mas só `invalidtoken` vira sessão expirada.
/// Usado nas exclusões: "accessexception" ali significa função não liberada
/// no serviço, não token inválido — não deve deslogar o usuário.
fn call_soft(token: &str, function: &str, params: Vec<(String, String)>) -> Result<Value, CoreError> {
    let value: Value = serde_json::from_str(&moodle_api(token, function, params)?)?;
    if let Some((code, message)) = api_error(&value) {
        if code == "invalidtoken" { return Err(CoreError::SessionExpired(message)); }
        return Err(CoreError::Network(format!("Moodle ({code}): {message}")));
    }
    Ok(value)
}

fn funcao_indisponivel(e: &CoreError) -> bool {
    match e {
        CoreError::Network(m) => {
            let m = m.to_lowercase();
            m.contains("accessexception") || m.contains("is not allowed")
            || m.contains("unknown function") || m.contains("invalid function")
        }
        _ => false,
    }
}

fn token_for(user: &str, pass: &str) -> Result<String, CoreError> {
    if user.trim().is_empty() || pass.is_empty() { return Err(CoreError::InvalidInput); }
    let data = get_moodle_token(user, pass)?;
    if !data.success { return Err(CoreError::SessionExpired(data.error_message)); }
    data.token.filter(|t| !t.trim().is_empty())
    .ok_or_else(|| CoreError::SessionExpired("Token do Moodle indisponível".into()))
}

fn site_user_id(token: &str) -> Result<i64, CoreError> {
    let site = api_value(token, "core_webservice_get_site_info", vec![])?;
    site.get("userid").and_then(Value::as_i64).filter(|id| *id > 0)
    .ok_or_else(|| CoreError::SessionExpired("ID do usuário Moodle indisponível".into()))
}

fn map_member(m: ApiMember) -> MoodleChatMember {
    MoodleChatMember { id: m.id, full_name: m.fullname, profile_image_url: m.profileimageurl }
}

fn map_message(m: ApiMessage) -> MoodleChatMessage {
    MoodleChatMessage {
        id: m.id, user_id_from: m.useridfrom, text: m.text,
        time_created: m.timecreated, time_read: m.timeread,
    }
}

fn map_conversation(c: ApiConversation) -> MoodleChatConversation {
    MoodleChatConversation {
        id: c.id, name: c.name.unwrap_or_default(), conversation_type: c.conversation_type,
        member_count: c.membercount, is_read: c.isread, unread_count: c.unreadcount,
        members: c.members.into_iter().map(map_member).collect(),
        messages: c.messages.into_iter().map(map_message).collect(),
    }
}

fn parse_conversation(value: Value) -> Result<MoodleChatConversation, CoreError> {
    Ok(map_conversation(serde_json::from_value(value)?))
}

fn fetch_conversations(token: &str, user_id: i64) -> Result<Vec<MoodleChatConversation>, CoreError> {
    let value = api_value(token, "core_message_get_conversations", vec![
        ("userid".into(), user_id.to_string()),
                          ("limitfrom".into(), "0".into()),
                          ("limitnum".into(), "100".into()),
    ])?;
    let raw = value.get("conversations").and_then(Value::as_array)
    .ok_or_else(|| CoreError::Parse("Lista de conversas ausente na resposta Moodle".into()))?;
    Ok(raw.iter().cloned().map(parse_conversation)
    .collect::<Result<Vec<_>, _>>()?.into_iter().filter(|c| c.id > 0).collect())
}

pub fn fetch_chats(user: &str, pass: &str) -> Result<MoodleChatData, CoreError> {
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    Ok(MoodleChatData { user_id, conversations: fetch_conversations(&token, user_id)? })
}

pub fn fetch_chat_messages(user: &str, pass: &str, conversation_id: i64) -> Result<MoodleChatMessagesData, CoreError> {
    if conversation_id <= 0 { return Err(CoreError::InvalidInput); }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let value = api_value(&token, "core_message_get_conversation_messages", vec![
        ("currentuserid".into(), user_id.to_string()),
                          ("convid".into(), conversation_id.to_string()),
                          ("limitfrom".into(), "0".into()),
                          ("limitnum".into(), "100".into()),
                          ("newest".into(), "1".into()),
    ])?;
    let payload: ApiConversation = serde_json::from_value(value)?;
    Ok(MoodleChatMessagesData {
        conversation_id: payload.id.max(conversation_id),
       members: payload.members.into_iter().map(map_member).collect(),
       messages: payload.messages.into_iter().map(map_message).collect(),
    })
}

pub fn mark_chat_read(user: &str, pass: &str, conversation_id: i64) -> Result<(), CoreError> {
    if conversation_id <= 0 { return Err(CoreError::InvalidInput); }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    api_value(&token, "core_message_mark_all_conversation_messages_as_read", vec![
        ("userid".into(), user_id.to_string()),
              ("conversationid".into(), conversation_id.to_string()),
    ])?;
    Ok(())
}

/// Apaga uma mensagem somente para o usuário atual.
/// `core_message_delete_message` recebe `messageid` e `userid` (o parâmetro
/// opcional `read` tem valor padrão no Moodle). `deleteforall` não faz parte
/// dessa função e causava `invalidparameter`.
pub fn delete_chat_message(user: &str, pass: &str, message_id: i64) -> Result<(), CoreError> {
    if message_id <= 0 { return Err(CoreError::InvalidInput); }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let result = call_soft(&token, "core_message_delete_message", vec![
        ("messageid".into(), message_id.to_string()),
        ("userid".into(), user_id.to_string()),
    ])?;
    if result.get("status").and_then(Value::as_bool) == Some(false) {
        return Err(CoreError::Network("O Moodle não confirmou a exclusão da mensagem".into()));
    }
    Ok(())
}

fn outro_participante(token: &str, user_id: i64, conversation_id: i64) -> Result<i64, CoreError> {
    fetch_conversations(token, user_id)?.iter()
    .find(|c| c.id == conversation_id)
    .and_then(|c| c.members.iter().find(|m| m.id != user_id && m.id > 0).map(|m| m.id))
    .ok_or_else(|| CoreError::Parse("Conversa não encontrada para exclusão.".into()))
}

/// Apaga a conversa PARA O USUÁRIO atual (o outro participante continua vendo).
/// Usa a função moderna (3.6+) e cai no legado se ela não estiver no serviço.
pub fn delete_chat_conversation(user: &str, pass: &str, conversation_id: i64) -> Result<(), CoreError> {
    if conversation_id <= 0 { return Err(CoreError::InvalidInput); }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    match call_soft(&token, "core_message_delete_conversations_by_id", vec![
        ("userid".into(), user_id.to_string()),
                    ("conversationids[0]".into(), conversation_id.to_string()),
    ]) {
        Ok(_) => Ok(()),
        Err(e) if funcao_indisponivel(&e) => {
            let outro = outro_participante(&token, user_id, conversation_id)?;
            call_soft(&token, "core_message_delete_conversation", vec![
                ("userid".into(), user_id.to_string()),
                      ("otheruserid".into(), outro.to_string()),
            ])?;
            Ok(())
        }
        Err(e) => Err(e),
    }
}

fn get_conversation_between_users(token: &str, user_id: i64, other_user_id: i64) -> Result<Option<MoodleChatConversation>, CoreError> {
    let value: Value = serde_json::from_str(&moodle_api(token, "core_message_get_conversation_between_users", vec![
        ("userid".into(), user_id.to_string()),
                                                        ("otheruserid".into(), other_user_id.to_string()),
                                                        ("includecontactrequests".into(), "0".into()),
                                                        ("includeprivacyinfo".into(), "0".into()),
                                                        ("memberlimit".into(), "0".into()),
                                                        ("memberoffset".into(), "0".into()),
                                                        ("messagelimit".into(), "100".into()),
                                                        ("messageoffset".into(), "0".into()),
                                                        ("newestmessagesfirst".into(), "1".into()),
    ])?)?;
    if let Some((code, message)) = api_error(&value) {
        if code == "invalidtoken" || code == "accessexception" { return Err(CoreError::SessionExpired(message)); }
        if code == "errorconversationdoesnotexist" { return Ok(None); }
        return Err(CoreError::Network(format!("Moodle ({code}): {message}")));
    }
    Ok(Some(parse_conversation(value)?))
}

pub fn open_chat_with_user(user: &str, pass: &str, recipient_id: i64) -> Result<MoodleChatOpenData, CoreError> {
    if recipient_id <= 0 { return Err(CoreError::InvalidInput); }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    Ok(match get_conversation_between_users(&token, user_id, recipient_id)? {
        Some(c) => MoodleChatOpenData { conversation_id: c.id, members: c.members, messages: c.messages },
       None => MoodleChatOpenData::default(),
    })
}

fn conversation_id_from_instant_response(value: &Value) -> Option<i64> {
    value.as_array()?.iter()
    .find_map(|i| i.get("conversationid").and_then(Value::as_i64)).filter(|id| *id > 0)
}

fn check_instant_send_response(value: &Value) -> Result<(), CoreError> {
    let Some(items) = value.as_array() else {
        return Err(CoreError::Parse("Resposta inválida ao enviar mensagem".into()));
    };
    if let Some(error) = items.iter().find_map(|i|
        i.get("errormessage").and_then(Value::as_str).filter(|s| !s.trim().is_empty())) {
        return Err(CoreError::Network(format!("Moodle: {error}")));
        }
        if items.is_empty() {
            return Err(CoreError::Network("O Moodle não confirmou o envio da mensagem".into()));
        }
        Ok(())
}

pub fn send_chat_message(user: &str, pass: &str, conversation_id: i64, recipient_id: i64, text: &str) -> Result<MoodleChatSendResult, CoreError> {
    let message = text.trim();
    if message.is_empty() || message.len() > 4000 { return Err(CoreError::InvalidInput); }
    if conversation_id <= 0 && recipient_id <= 0 { return Err(CoreError::InvalidInput); }
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;

    if conversation_id > 0 {
        api_value(&token, "core_message_send_messages_to_conversation", vec![
            ("conversationid".into(), conversation_id.to_string()),
                  ("messages[0][text]".into(), message.to_string()),
                  ("messages[0][textformat]".into(), "0".into()),
        ])?;
        return Ok(MoodleChatSendResult { conversation_id });
    }

    let response = api_value(&token, "core_message_send_instant_messages", vec![
        ("messages[0][touserid]".into(), recipient_id.to_string()),
                             ("messages[0][text]".into(), message.to_string()),
                             ("messages[0][textformat]".into(), "0".into()),
    ])?;
    check_instant_send_response(&response)?;
    if let Some(id) = conversation_id_from_instant_response(&response) {
        return Ok(MoodleChatSendResult { conversation_id: id });
    }
    if let Some(c) = get_conversation_between_users(&token, user_id, recipient_id)? {
        return Ok(MoodleChatSendResult { conversation_id: c.id });
    }
    let id = fetch_conversations(&token, user_id)?.iter()
    .find(|c| c.conversation_type == 1 && c.members.iter().any(|m| m.id == recipient_id))
    .map(|c| c.id)
    .ok_or_else(|| CoreError::Parse("Mensagem enviada, mas a conversa não foi localizada".into()))?;
    Ok(MoodleChatSendResult { conversation_id: id })
}

fn role_labels(value: Option<&Value>) -> Vec<String> {
    fn collect(value: &Value, out: &mut Vec<String>) {
        match value {
            Value::String(l) if !l.trim().is_empty() => out.push(l.trim().to_lowercase()),
            Value::Array(items) => items.iter().for_each(|i| collect(i, out)),
            Value::Object(fields) => fields.values().for_each(|v| collect(v, out)),
            _ => {}
        }
    }
    let mut labels = Vec::new();
    if let Some(v) = value.filter(|v| !v.is_null()) { collect(v, &mut labels); }
    labels.sort(); labels.dedup(); labels
}

fn is_teacher(roles: Option<&Value>) -> bool {
    role_labels(roles).iter().any(|label| {
        let n: String = label.chars().filter(|c| c.is_alphanumeric()).collect();
        ["prof", "docent", "teacher", "instructor", "instrutor", "lecturer", "tutor"]
        .iter().any(|needle| n.contains(needle))
    })
}

pub fn fetch_chat_teachers(user: &str, pass: &str) -> Result<Vec<MoodleChatTeacher>, CoreError> {
    let token = token_for(user, pass)?;
    let user_id = site_user_id(&token)?;
    let courses: Vec<ApiCourse> = serde_json::from_value(api_value(&token, "core_enrol_get_users_courses", vec![
        ("userid".into(), user_id.to_string()), ("returnusercount".into(), "0".into()),
    ])?)?;

    let mut teachers: HashMap<i64, MoodleChatTeacher> = HashMap::new();
    let mut first_error: Option<CoreError> = None;
    let mut saw_participants = false;
    let mut saw_roles = false;

    for course in courses {
        if course.id <= 0 { continue; }
        let explicit = vec![
            ("courseid".into(), course.id.to_string()),
            ("options[0][name]".into(), "userfields".into()),
            ("options[0][value]".into(), "id,firstname,lastname,fullname,email,profileimageurl,roles".into()),
        ];
        let default = vec![("courseid".into(), course.id.to_string())];

        let mut users: Vec<ApiEnrolledUser> = match api_value(&token, "core_enrol_get_enrolled_users", explicit) {
            Ok(v) => serde_json::from_value(v)?,
            Err(explicit_error) => match api_value(&token, "core_enrol_get_enrolled_users", default.clone()) {
                Ok(v) => serde_json::from_value(v)?,
                Err(_) => { if first_error.is_none() { first_error = Some(explicit_error); } continue; }
            },
        };

        if !users.is_empty() && users.iter().all(|u| role_labels(u.roles.as_ref()).is_empty()) {
            if let Ok(v) = api_value(&token, "core_enrol_get_enrolled_users", default) {
                if let Ok(fb) = serde_json::from_value::<Vec<ApiEnrolledUser>>(v) {
                    if fb.iter().any(|u| !role_labels(u.roles.as_ref()).is_empty()) { users = fb; }
                }
            }
        }

        if !users.is_empty() { saw_participants = true; }
        for enrolled in users {
            if !role_labels(enrolled.roles.as_ref()).is_empty() { saw_roles = true; }
            if enrolled.id <= 0 || enrolled.id == user_id || !is_teacher(enrolled.roles.as_ref()) { continue; }
            let name = if !enrolled.fullname.trim().is_empty() {
                enrolled.fullname.trim().to_string()
            } else {
                format!("{} {}", enrolled.firstname.trim(), enrolled.lastname.trim()).trim().to_string()
            };
            if name.is_empty() { continue; }
            let course_label = if !course.shortname.trim().is_empty() {
                format!("{} — {}", course.shortname.trim(), course.fullname.trim())
            } else { course.fullname.trim().to_string() };
            let entry = teachers.entry(enrolled.id).or_insert_with(|| MoodleChatTeacher {
                id: enrolled.id, full_name: name, email: enrolled.email,
                profile_image_url: enrolled.profileimageurl, courses: Vec::new(),
            });
            if !course_label.is_empty() && !entry.courses.contains(&course_label) {
                entry.courses.push(course_label);
            }
        }
    }

    if teachers.is_empty() {
        if let Some(e) = first_error { return Err(e); }
        if saw_participants && !saw_roles {
            return Err(CoreError::Parse(
                "O Moodle não informou os papéis dos participantes; não é possível identificar professores.".into()));
        }
    }
    let mut result: Vec<MoodleChatTeacher> = teachers.into_values().collect();
    result.sort_by(|a, b| a.full_name.to_lowercase().cmp(&b.full_name.to_lowercase()));
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::{funcao_indisponivel, is_teacher, role_labels, ApiConversation, ApiCourse, ApiEnrolledUser, ApiMessage};
    use crate::error::CoreError;
    use serde_json::json;

    #[test]
    fn nullable_conversation_fields_are_accepted() {
        let c: ApiConversation = serde_json::from_str(
            r#"{"id":42,"type":null,"membercount":null,"unreadcount":null,
            "members":[{"id":null,"fullname":"Professor"}],
            "messages":[{"id":null,"useridfrom":null,"timecreated":null,"timeread":null,"text":"Olá"}]}"#).unwrap();
            assert_eq!(c.id, 42);
            assert_eq!(c.conversation_type, 0);
            assert_eq!(c.messages[0].timeread, 0);
    }

    #[test]
    fn timeread_is_parsed_when_present() {
        let m: ApiMessage = serde_json::from_str(
            r#"{"id":1,"useridfrom":2,"timecreated":100,"timeread":200,"text":"oi"}"#).unwrap();
            assert_eq!(m.timeread, 200);
    }

    #[test]
    fn nullable_course_and_user_ids_are_zero() {
        let c: ApiCourse = serde_json::from_str(r#"{"id":null}"#).unwrap();
        let u: ApiEnrolledUser = serde_json::from_str(r#"{"id":null}"#).unwrap();
        assert_eq!(c.id, 0);
        assert_eq!(u.id, 0);
    }

    #[test]
    fn recognizes_teacher_roles() {
        let roles = json!([{"shortname":"editingteacher","name":"Professor editor"}]);
        assert!(is_teacher(Some(&roles)));
        assert!(is_teacher(Some(&json!({"assignedroles":[{"name":"Docente"}]}))));
        assert!(is_teacher(Some(&json!("Tutor da disciplina"))));
        assert!(!is_teacher(Some(&json!([{"shortname":"student"}]))));
        assert!(!is_teacher(None));
        assert_eq!(role_labels(Some(&roles)).len(), 2);
    }

    #[test]
    fn detecta_funcao_nao_liberada_no_servico() {
        let e = CoreError::Network("Moodle (accessexception): Access to the function ... is not allowed".into());
        assert!(funcao_indisponivel(&e));
        assert!(!funcao_indisponivel(&CoreError::Network("Moodle (errordeletingmessage): negado".into())));
        assert!(!funcao_indisponivel(&CoreError::SessionExpired("x".into())));
    }
}
