#pragma once
#ifdef __cplusplus
extern "C" {
#endif

void openfei_free_string(char* ptr);

/* ---------------- Sessões ---------------- */
void openfei_clear_session(void);
void openfei_clear_moodle_session(void);

/* ---------------- Rede / login ---------------- */
char* openfei_is_online(void);
char* openfei_login(const char* user, const char* pass);
char* openfei_moodle_login(const char* user, const char* pass);

/* ---------------- FEI ---------------- */
char* openfei_fetch_disciplinas(void);
char* openfei_fetch_notas(void);
char* openfei_fetch_medias(void);
char* openfei_fetch_aulas(void);
char* openfei_fetch_perfil(void);
char* openfei_fetch_provas_fei(void);
char* openfei_fetch_boletos(void);
char* openfei_download_boleto(const char* titulo_id, const char* vencimento, const char* out_dir);

/* ---------------- Moodle ---------------- */
char* openfei_fetch_eventos_moodle(const char* user, const char* pass);
char* openfei_fetch_chats(const char* user, const char* pass);
char* openfei_fetch_chat_messages(const char* user, const char* pass, const char* conversation_id);
char* openfei_fetch_chat_teachers(const char* user, const char* pass);
char* openfei_open_chat_with_user(const char* user, const char* pass, const char* recipient_id);
char* openfei_send_chat_message(const char* user, const char* pass, const char* conversation_id,
                                const char* recipient_id, const char* message);
char* openfei_mark_chat_read(const char* user, const char* pass, const char* conversation_id);
/* delete_for_all: "1" = apagar para todos, "0" = só para mim. */
char* openfei_delete_chat_message(const char* user, const char* pass,
                                  const char* message_id, const char* delete_for_all);
char* openfei_delete_chat_conversation(const char* user, const char* pass, const char* conversation_id);
char* openfei_download_anexo_moodle(const char* user, const char* pass, const char* url,
                                    const char* nome, const char* out_dir);

#ifdef __cplusplus
}
#endif