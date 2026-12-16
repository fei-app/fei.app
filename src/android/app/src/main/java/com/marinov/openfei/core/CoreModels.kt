package com.marinov.openfei.core

data class CoreError(val message: String, val code: String)

sealed class CoreResult<out T> {
    data class Success<T>(val data: T) : CoreResult<T>()
    data class Error(val message: String, val code: String) : CoreResult<Nothing>()
}

data class CoreCookie(val origin: String = "", val cookieLine: String = "")

data class CoreLoginData(
    val success: Boolean = false,
    val errorMessage: String = "",
    val isNetworkError: Boolean = false,
    val cookies: List<CoreCookie> = emptyList()
)

data class CoreMoodleTokenData(
    val success: Boolean = false,
    val errorMessage: String = "",
    val isNetworkError: Boolean = false,
    val token: String? = null,
    val cookies: List<CoreCookie> = emptyList()
)

data class CoreDisciplina(val codigo: String = "", val nome: String = "")

data class CoreNota(
    val codigoDisciplina: String = "",
    val nomeDisciplina: String = "",
    val tipoProva: String = "",
    val valor: String = ""
)

data class CorePerfil(
    val nome: String = "",
    val matricula: String = "",
    val curso: String = "",
    val email: String = ""
)

data class CoreAula(
    val diaSemana: String = "",
    val codigoDisciplina: String = "",
    val nomeDisciplina: String = "",
    val sala: String = "",
    val horaInicio: String = "",
    val horaFim: String = ""
)

data class CoreProvaCalendario(
    val disciplina: String = "",
    val nomeDisciplina: String = "",
    val dataProva: String = "",
    val hora: String = "",
    val sala: String? = null,
    val coordenador: String = "",
    val tipoProva: String = "",
    val descricao: String = "",
    val anexos: List<CoreAnexoMoodle> = emptyList()
)

data class CoreAnexoMoodle(
    val nome: String = "",
    val url: String = "",
    val tamanho: Long = 0L,
    val mimeType: String = "",
    val modificado: Long = 0L
)

data class CoreBoleto(
    val vencimento: String = "",
    val status: String = "",
    val dataPagamento: String = "",
    val tituloId: String = ""
)

data class CoreDownloadAnexoResult(val path: String = "", val size: Long = 0L, val mimeType: String = "")
data class CoreDownloadBoletoResult(val path: String = "", val size: Int = 0)

data class CoreChatMember(
    val id: Long = 0L,
    val fullName: String = "",
    val profileImageUrl: String = ""
)

data class CoreChatMessage(
    val id: Long = 0L,
    val userIdFrom: Long = 0L,
    val text: String = "",
    val timeCreated: Long = 0L,
    /** Unix ts em que a mensagem foi lida pelo destinatário; 0 = não lida/indisponível. */
    val timeRead: Long = 0L
)

data class CoreChatConversation(
    val id: Long = 0L,
    val name: String = "",
    val conversationType: Long = 0L,
    val memberCount: Long = 0L,
    val isRead: Boolean = true,
    val unreadCount: Long = 0L,
    val members: List<CoreChatMember> = emptyList(),
    val messages: List<CoreChatMessage> = emptyList()
)

data class CoreChatData(
    val userId: Long = 0L,
    val conversations: List<CoreChatConversation> = emptyList()
)

data class CoreChatMessagesData(
    val conversationId: Long = 0L,
    val members: List<CoreChatMember> = emptyList(),
    val messages: List<CoreChatMessage> = emptyList()
)

data class CoreChatTeacher(
    val id: Long = 0L,
    val fullName: String = "",
    val email: String = "",
    val profileImageUrl: String = "",
    val courses: List<String> = emptyList()
)

data class CoreChatOpenData(
    val conversationId: Long = 0L,
    val members: List<CoreChatMember> = emptyList(),
    val messages: List<CoreChatMessage> = emptyList()
)

data class CoreChatSendResult(val conversationId: Long = 0L)