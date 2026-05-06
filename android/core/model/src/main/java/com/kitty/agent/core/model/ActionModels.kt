package com.kitty.agent.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AgentAction(
    val type: AgentActionType,
    val targetElementId: Int? = null,
    val text: String? = null,
    val appPackageName: String? = null,
    val url: String? = null,
    val phoneNumber: String? = null,
    val emailAddress: String? = null,
    val subject: String? = null,
    val amount: Int? = null,
)

@Serializable
enum class AgentActionType {
    @SerialName("tap")
    Tap,

    @SerialName("long_press")
    LongPress,

    @SerialName("type_text")
    TypeText,

    @SerialName("back")
    Back,

    @SerialName("home")
    Home,

    @SerialName("open_app")
    OpenApp,

    @SerialName("open_url")
    OpenUrl,

    @SerialName("share_text")
    ShareText,

    @SerialName("dial")
    Dial,

    @SerialName("compose_email")
    ComposeEmail,

    @SerialName("scroll_up")
    ScrollUp,

    @SerialName("scroll_down")
    ScrollDown,

    @SerialName("wait")
    Wait,

    @SerialName("done")
    Done,
}

@Serializable
data class ActionResult(
    val success: Boolean,
    val message: String,
    val channel: ActionExecutionChannel = ActionExecutionChannel.Internal,
)

@Serializable
enum class ActionExecutionChannel {
    @SerialName("internal")
    Internal,

    @SerialName("android_intent")
    AndroidIntent,

    @SerialName("accessibility")
    Accessibility,
}
