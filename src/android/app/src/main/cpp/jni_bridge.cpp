#include <jni.h>
#include <string>
#include "openfei_core.h"

static std::string jstring_to_string(JNIEnv* env, jstring js) {
    if (!js) return "";
    const char* chars = env->GetStringUTFChars(js, nullptr);
    std::string result(chars);
    env->ReleaseStringUTFChars(js, chars);
    return result;
}

static jstring char_to_jstring(JNIEnv* env, const char* s) { return env->NewStringUTF(s); }

static jstring call_rust_no_args(JNIEnv* env, char* (*fn)()) {
    char* raw = fn();
    jstring result = char_to_jstring(env, raw);
    openfei_free_string(raw);
    return result;
}

static jstring call_rust_two_args(JNIEnv* env, jstring a, jstring b,
                                  char* (*fn)(const char*, const char*)) {
    std::string arg1 = jstring_to_string(env, a);
    std::string arg2 = jstring_to_string(env, b);
    char* raw = fn(arg1.c_str(), arg2.c_str());
    jstring result = char_to_jstring(env, raw);
    openfei_free_string(raw);
    return result;
}

static jstring call_rust_three_args(JNIEnv* env, jstring a, jstring b, jstring c,
                                    char* (*fn)(const char*, const char*, const char*)) {
    std::string arg1 = jstring_to_string(env, a);
    std::string arg2 = jstring_to_string(env, b);
    std::string arg3 = jstring_to_string(env, c);
    char* raw = fn(arg1.c_str(), arg2.c_str(), arg3.c_str());
    jstring result = char_to_jstring(env, raw);
    openfei_free_string(raw);
    return result;
}

static jstring call_rust_four_args(JNIEnv* env, jstring a, jstring b, jstring c, jstring d,
                                   char* (*fn)(const char*, const char*, const char*, const char*)) {
    std::string arg1 = jstring_to_string(env, a);
    std::string arg2 = jstring_to_string(env, b);
    std::string arg3 = jstring_to_string(env, c);
    std::string arg4 = jstring_to_string(env, d);
    char* raw = fn(arg1.c_str(), arg2.c_str(), arg3.c_str(), arg4.c_str());
    jstring result = char_to_jstring(env, raw);
    openfei_free_string(raw);
    return result;
}

static jstring call_rust_five_args(JNIEnv* env, jstring a, jstring b, jstring c, jstring d, jstring e,
                                   char* (*fn)(const char*, const char*, const char*, const char*, const char*)) {
    std::string arg1 = jstring_to_string(env, a);
    std::string arg2 = jstring_to_string(env, b);
    std::string arg3 = jstring_to_string(env, c);
    std::string arg4 = jstring_to_string(env, d);
    std::string arg5 = jstring_to_string(env, e);
    char* raw = fn(arg1.c_str(), arg2.c_str(), arg3.c_str(), arg4.c_str(), arg5.c_str());
    jstring result = char_to_jstring(env, raw);
    openfei_free_string(raw);
    return result;
}

// ---------------------------------------------------------------------
// Rede / login
// ---------------------------------------------------------------------
extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeIsOnline(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_is_online);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeLogin(JNIEnv* env, jobject, jstring user, jstring pass) {
    return call_rust_two_args(env, user, pass, openfei_login);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeMoodleLogin(JNIEnv* env, jobject, jstring user, jstring pass) {
    return call_rust_two_args(env, user, pass, openfei_moodle_login);
}

// ---------------------------------------------------------------------
// FEI
// ---------------------------------------------------------------------
extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchDisciplinas(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_fetch_disciplinas);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchNotas(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_fetch_notas);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchMedias(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_fetch_medias);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchAulas(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_fetch_aulas);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchPerfil(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_fetch_perfil);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchProvasFei(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_fetch_provas_fei);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchBoletos(JNIEnv* env, jobject) {
    return call_rust_no_args(env, openfei_fetch_boletos);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeDownloadBoleto(
        JNIEnv* env, jobject, jstring tituloId, jstring vencimento, jstring outDir) {
    return call_rust_three_args(env, tituloId, vencimento, outDir, openfei_download_boleto);
}

// ---------------------------------------------------------------------
// Moodle
// ---------------------------------------------------------------------
extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchEventosMoodle(
        JNIEnv* env, jobject, jstring user, jstring pass) {
    return call_rust_two_args(env, user, pass, openfei_fetch_eventos_moodle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchChats(
        JNIEnv* env, jobject, jstring user, jstring pass) {
    return call_rust_two_args(env, user, pass, openfei_fetch_chats);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchChatMessages(
        JNIEnv* env, jobject, jstring user, jstring pass, jstring conversationId) {
    return call_rust_three_args(env, user, pass, conversationId, openfei_fetch_chat_messages);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeFetchChatTeachers(
        JNIEnv* env, jobject, jstring user, jstring pass) {
    return call_rust_two_args(env, user, pass, openfei_fetch_chat_teachers);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeOpenChatWithUser(
        JNIEnv* env, jobject, jstring user, jstring pass, jstring recipientId) {
    return call_rust_three_args(env, user, pass, recipientId, openfei_open_chat_with_user);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeSendChatMessage(
        JNIEnv* env, jobject, jstring user, jstring pass, jstring conversationId,
        jstring recipientId, jstring message) {
    return call_rust_five_args(env, user, pass, conversationId, recipientId, message,
                               openfei_send_chat_message);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeMarkChatRead(
        JNIEnv* env, jobject, jstring user, jstring pass, jstring conversationId) {
    return call_rust_three_args(env, user, pass, conversationId, openfei_mark_chat_read);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeDeleteChatMessage(
        JNIEnv* env, jobject, jstring user, jstring pass, jstring messageId, jstring deleteForAll) {
    return call_rust_four_args(env, user, pass, messageId, deleteForAll, openfei_delete_chat_message);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeDeleteChatConversation(
        JNIEnv* env, jobject, jstring user, jstring pass, jstring conversationId) {
    return call_rust_three_args(env, user, pass, conversationId, openfei_delete_chat_conversation);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeDownloadAnexoMoodle(
        JNIEnv* env, jobject, jstring user, jstring pass, jstring url, jstring nome, jstring outDir) {
    return call_rust_five_args(env, user, pass, url, nome, outDir, openfei_download_anexo_moodle);
}

// ---------------------------------------------------------------------
// Sessões
// ---------------------------------------------------------------------
extern "C" JNIEXPORT void JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeClearSession(JNIEnv*, jobject) {
    openfei_clear_session();
}

extern "C" JNIEXPORT void JNICALL
Java_com_marinov_openfei_core_OpenFeiCore_nativeClearMoodleSession(JNIEnv*, jobject) {
    openfei_clear_moodle_session();
}