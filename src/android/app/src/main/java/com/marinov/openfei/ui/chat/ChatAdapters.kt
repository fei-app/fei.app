package com.marinov.openfei.ui.chat

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.shape.ShapeAppearanceModel
import com.marinov.openfei.R
import com.marinov.openfei.core.CoreChatConversation
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.data.ChatRepository
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun dp(view: View, value: Int): Int =
    (value * view.resources.displayMetrics.density).toInt()

internal fun formatChatTime(ts: Long): String {
    if (ts <= 0L) return ""
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts * 1000))
}

internal fun chatDayKey(ts: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = ts * 1000 }
    return "${c.get(Calendar.YEAR)}-${c.get(Calendar.DAY_OF_YEAR)}"
}

internal fun chatDateLabel(view: View, ts: Long): String {
    val then = Calendar.getInstance().apply { timeInMillis = ts * 1000 }
    val hoje = Calendar.getInstance()
    val ontem = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    fun same(a: Calendar, b: Calendar) =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
                a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    return when {
        same(then, hoje) -> view.context.getString(R.string.chat_date_today)
        same(then, ontem) -> view.context.getString(R.string.chat_date_yesterday)
        then.get(Calendar.YEAR) == hoje.get(Calendar.YEAR) ->
            SimpleDateFormat("d 'de' MMMM", Locale.getDefault()).format(Date(ts * 1000))
        else -> SimpleDateFormat("d 'de' MMMM 'de' yyyy", Locale.getDefault()).format(Date(ts * 1000))
    }
}

private fun oval(view: View, color: Int): GradientDrawable =
    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

// ------------------------------------------------------------------ lista

class ConversationAdapter(
    private val onClick: (CoreChatConversation) -> Unit,
    private val onLongClick: (CoreChatConversation) -> Unit
) : RecyclerView.Adapter<ConversationAdapter.Holder>() {

    private var items: List<CoreChatConversation> = emptyList()
    private var userId = 0L

    fun submit(list: List<CoreChatConversation>, currentUserId: Long) {
        items = list.toList(); userId = currentUserId; notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_chat_conversation, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])
    override fun getItemCount() = items.size

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val avatar: TextView = view.findViewById(R.id.chat_avatar)
        private val title: TextView = view.findViewById(R.id.chat_title)
        private val preview: TextView = view.findViewById(R.id.chat_preview)
        private val time: TextView = view.findViewById(R.id.chat_time)
        private val badge: TextView = view.findViewById(R.id.chat_badge)
        private val card: MaterialCardView = view as MaterialCardView

        fun bind(item: CoreChatConversation) {
            val ctx = itemView.context
            val name = ChatRepository.conversationTitle(item, userId, ctx)
            val last = item.messages.maxByOrNull { it.timeCreated }
            val unread = item.unreadCount > 0L
            title.text = name
            title.setTypeface(null, if (unread) Typeface.BOLD else Typeface.NORMAL)
            avatar.text = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            avatar.background = oval(
                itemView, MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorPrimaryContainer)
            )
            preview.text = ChatRepository.toPlainText(last?.text.orEmpty())
                .replace("\n", " ")
                .ifBlank { ctx.getString(R.string.chat_empty_message) }
            preview.setTypeface(null, if (unread) Typeface.BOLD else Typeface.NORMAL)
            time.text = if (last != null) chatDateLabel(itemView, last.timeCreated) else ""
            badge.isVisible = unread
            badge.text = if (item.unreadCount > 99L) "99+" else item.unreadCount.toString()
            badge.background = oval(itemView, MaterialColors.getColor(itemView, androidx.appcompat.R.attr.colorPrimary))
            card.strokeWidth = if (unread) dp(itemView, 1) else 0
            card.strokeColor = MaterialColors.getColor(itemView, androidx.appcompat.R.attr.colorPrimary)
            card.setOnClickListener { onClick(item) }
            card.setOnLongClickListener { onLongClick(item); true }
        }
    }
}

// ------------------------------------------------------------- professores

class TeacherAdapter(
    private val onClick: (CoreChatTeacher) -> Unit
) : RecyclerView.Adapter<TeacherAdapter.Holder>() {

    private var items: List<CoreChatTeacher> = emptyList()

    fun submit(list: List<CoreChatTeacher>) { items = list.toList(); notifyDataSetChanged() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_chat_teacher, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])
    override fun getItemCount() = items.size

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val avatar: TextView = view.findViewById(R.id.teacher_avatar)
        private val name: TextView = view.findViewById(R.id.teacher_name)
        private val courses: TextView = view.findViewById(R.id.teacher_courses)

        fun bind(item: CoreChatTeacher) {
            name.text = item.fullName
            avatar.text = item.fullName.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            avatar.background = oval(
                itemView, MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorSecondaryContainer)
            )
            avatar.setTextColor(
                MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSecondaryContainer)
            )
            courses.text = item.courses.joinToString(" • ")
            courses.isVisible = item.courses.isNotEmpty()
            itemView.setOnClickListener { onClick(item) }
        }
    }
}

// --------------------------------------------------------------- mensagens

sealed class ChatRow {
    data class Date(val key: String, val label: String) : ChatRow()
    object UnreadDivider : ChatRow()
    data class Message(
        val key: String,
        val messageId: Long,
        val text: String,
        val time: Long,
        val own: Boolean,
        val unread: Boolean,
        val sender: String?,
        val status: Int,
        val retryLocalId: Long? = null
    ) : ChatRow()
}

class MessageAdapter(
    private val onRetry: (Long) -> Unit,
    private val onLongPress: (ChatRow.Message) -> Unit
) : ListAdapter<ChatRow, RecyclerView.ViewHolder>(DIFF) {

    companion object {
        const val STATUS_SENDING = 1
        const val STATUS_SENT = 2
        const val STATUS_READ = 3
        const val STATUS_FAILED = 4
        private const val TYPE_DIVIDER = 0
        private const val TYPE_MESSAGE = 1
        private const val TYPE_DATE = 2

        private val DIFF = object : DiffUtil.ItemCallback<ChatRow>() {
            override fun areItemsTheSame(a: ChatRow, b: ChatRow) = when {
                a is ChatRow.UnreadDivider && b is ChatRow.UnreadDivider -> true
                a is ChatRow.Date && b is ChatRow.Date -> a.key == b.key
                a is ChatRow.Message && b is ChatRow.Message -> a.key == b.key
                else -> false
            }
            override fun areContentsTheSame(a: ChatRow, b: ChatRow) = a == b
        }
    }

    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is ChatRow.UnreadDivider -> TYPE_DIVIDER
        is ChatRow.Date -> TYPE_DATE
        is ChatRow.Message -> TYPE_MESSAGE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_DIVIDER -> DividerHolder(inflater.inflate(R.layout.item_chat_unread_divider, parent, false))
            TYPE_DATE -> DateHolder(inflater.inflate(R.layout.item_chat_date_divider, parent, false))
            else -> MessageHolder(inflater.inflate(R.layout.item_chat_message, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is ChatRow.Message -> (holder as? MessageHolder)?.bind(row)
            is ChatRow.Date -> (holder as? DateHolder)?.bind(row)
            else -> Unit
        }
    }

    class DividerHolder(view: View) : RecyclerView.ViewHolder(view)

    class DateHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val label: TextView = view.findViewById(R.id.txt_chat_date)
        fun bind(row: ChatRow.Date) { label.text = row.label }
    }

    inner class MessageHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val card: MaterialCardView = view.findViewById(R.id.msg_card)
        private val sender: TextView = view.findViewById(R.id.msg_sender)
        private val text: TextView = view.findViewById(R.id.msg_text)
        private val time: TextView = view.findViewById(R.id.msg_time)
        private val status: TextView = view.findViewById(R.id.msg_status)

        fun bind(row: ChatRow.Message) {
            val ctx = itemView.context
            val own = row.own
            val lp = card.layoutParams as FrameLayout.LayoutParams
            lp.gravity = if (own) Gravity.END else Gravity.START
            lp.marginStart = if (own) dp(itemView, 48) else 0
            lp.marginEnd = if (own) 0 else dp(itemView, 48)
            card.layoutParams = lp

            val corner = dp(itemView, 22).toFloat()
            val tail = dp(itemView, 6).toFloat()
            card.shapeAppearanceModel = ShapeAppearanceModel.builder()
                .setAllCornerSizes(corner)
                .setBottomRightCornerSize(if (own) tail else corner)
                .setBottomLeftCornerSize(if (own) corner else tail)
                .build()

            if (own) {
                card.setCardBackgroundColor(MaterialColors.getColor(card, androidx.appcompat.R.attr.colorPrimary))
                card.strokeWidth = 0
                val on = MaterialColors.getColor(card, com.google.android.material.R.attr.colorOnPrimary)
                text.setTextColor(on); time.setTextColor(on); status.setTextColor(on)
                time.alpha = 0.75f; status.alpha = 0.9f
            } else {
                card.setCardBackgroundColor(
                    MaterialColors.getColor(card, com.google.android.material.R.attr.colorSurfaceVariant)
                )
                card.strokeColor = if (row.unread)
                    MaterialColors.getColor(card, androidx.appcompat.R.attr.colorPrimary)
                else MaterialColors.getColor(card, com.google.android.material.R.attr.colorOutlineVariant)
                card.strokeWidth = dp(itemView, if (row.unread) 2 else 1)
                val on = MaterialColors.getColor(card, com.google.android.material.R.attr.colorOnSurfaceVariant)
                text.setTextColor(on); time.setTextColor(on); time.alpha = 0.8f
            }

            sender.isVisible = !own && !row.sender.isNullOrBlank()
            sender.text = row.sender.orEmpty()
            sender.setTextColor(MaterialColors.getColor(card, androidx.appcompat.R.attr.colorPrimary))

            text.text = row.text
            text.maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.72).toInt()
                .coerceAtMost(dp(itemView, 340))
            time.text = formatChatTime(row.time)

            when (row.status) {
                STATUS_SENDING -> { status.isVisible = true; status.setText(R.string.chat_status_sending) }
                STATUS_SENT -> { status.isVisible = true; status.text = "✓ " + ctx.getString(R.string.chat_status_sent) }
                STATUS_READ -> { status.isVisible = true; status.text = "✓✓ " + ctx.getString(R.string.chat_status_read) }
                STATUS_FAILED -> {
                    status.isVisible = true
                    status.setText(R.string.chat_status_failed)
                    status.setTextColor(MaterialColors.getColor(card, androidx.appcompat.R.attr.colorError))
                    status.alpha = 1f
                }
                else -> status.isVisible = false
            }

            val retryId = row.retryLocalId
            card.isClickable = true
            card.setOnClickListener(
                if (row.status == STATUS_FAILED && retryId != null) View.OnClickListener { onRetry(retryId) } else null
            )
            card.setOnLongClickListener { onLongPress(row); true }
        }
    }
}