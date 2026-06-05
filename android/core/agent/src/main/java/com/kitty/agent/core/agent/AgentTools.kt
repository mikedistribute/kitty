package com.kitty.agent.core.agent

import com.kitty.agent.core.model.ToolDefinition
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Client-side tools Kitty exposes to agent runtimes:
 *  - [controlPhone] — perform one phone action.
 *  - [searchWeb] — search the live web through the worker.
 *  - [getDeviceInfo] — read the phone's own state (battery, storage, …).
 *  - [getNotifications] — read the phone's active notifications.
 *
 * The legacy Claude worker additionally attaches Anthropic's `web_search`
 * server tool, which runs without any client round-trip.
 */
internal object AgentTools {

    const val CONTROL_PHONE = "control_phone"
    const val SEARCH_WEB = "search_web"
    const val GET_DEVICE_INFO = "get_device_info"
    const val GET_NOTIFICATIONS = "get_notifications"

    /** Categories accepted by [getDeviceInfo]. */
    val DEVICE_INFO_CATEGORIES = listOf(
        "battery", "storage", "screen", "device", "time", "network", "all",
    )

    private val ACTION_TYPES = listOf(
        "tap", "tap_at", "long_press", "type_text", "back", "home",
        "open_app", "open_url", "share_text", "dial", "compose_email",
        "scroll_up", "scroll_down", "wait",
    )

    val getDeviceInfo: ToolDefinition = ToolDefinition(
        name = GET_DEVICE_INFO,
        description = """
            Read the phone's own state directly, with no UI navigation: battery,
            storage, screen, device model/OS, time, or network. Use this to
            answer questions about the phone itself instead of opening Settings.
        """.trimIndent(),
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("category") {
                    put("type", "string")
                    putJsonArray("enum") { DEVICE_INFO_CATEGORIES.forEach { add(it) } }
                    put("description", "Which info to read. Use 'all' for a full summary.")
                }
            }
            putJsonArray("required") { add("category") }
        },
    )

    val getNotifications: ToolDefinition = ToolDefinition(
        name = GET_NOTIFICATIONS,
        description = """
            Read the phone's current notifications (app, title, text, time). Use
            this to answer questions like "what did I miss?" or "any messages
            from someone?". Requires the user to have granted Notification access.
        """.trimIndent(),
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {}
        },
    )

    val searchWeb: ToolDefinition = ToolDefinition(
        name = SEARCH_WEB,
        description = """
            Search the live web for current facts, news, prices, schedules,
            product details, local recommendations, or anything likely to have
            changed. Use this before answering questions that depend on recent
            or external information. The worker uses hosted search rather than
            local scraping.
        """.trimIndent(),
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("query") {
                    put("type", "string")
                    put("description", "The exact web search question to answer.")
                }
                putJsonObject("allowedDomains") {
                    put("type", "array")
                    put("description", "Optional domain allow-list, without https://, for targeted searches.")
                    putJsonObject("items") {
                        put("type", "string")
                    }
                }
                putJsonObject("externalWebAccess") {
                    put("type", "boolean")
                    put("description", "Set false only if the user explicitly asks to avoid live web access.")
                }
            }
            putJsonArray("required") { add("query") }
        },
    )

    val controlPhone: ToolDefinition = ToolDefinition(
        name = CONTROL_PHONE,
        description = """
            Perform ONE action on the user's Android phone. Call this repeatedly,
            one action at a time; after each call you receive the action's result
            and the updated screen. Only use this for things that must happen on
            the device — never for questions you can simply answer.
        """.trimIndent(),
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("type") {
                    put("type", "string")
                    putJsonArray("enum") { ACTION_TYPES.forEach { add(it) } }
                    put("description", "Which phone action to perform.")
                }
                putJsonObject("targetElementId") {
                    put("type", "integer")
                    put(
                        "description",
                        "The [id] of the screen element to act on " +
                            "(tap, long_press, type_text, and optionally scroll).",
                    )
                }
                putJsonObject("x") {
                    put("type", "integer")
                    put(
                        "description",
                        "For tap_at: horizontal position 0–1000 (0 = left edge, " +
                            "1000 = right edge), read off the screenshot.",
                    )
                }
                putJsonObject("y") {
                    put("type", "integer")
                    put(
                        "description",
                        "For tap_at: vertical position 0–1000 (0 = top edge, " +
                            "1000 = bottom edge), read off the screenshot.",
                    )
                }
                putJsonObject("text") {
                    put("type", "string")
                    put("description", "Text to type (type_text) or to share (share_text).")
                }
                putJsonObject("appPackageName") {
                    put("type", "string")
                    put(
                        "description",
                        "App package or friendly label for open_app, " +
                            "e.g. com.spotify.music or Spotify.",
                    )
                }
                putJsonObject("url") {
                    put("type", "string")
                    put("description", "URL for open_url.")
                }
                putJsonObject("phoneNumber") {
                    put("type", "string")
                    put("description", "Phone number for dial.")
                }
                putJsonObject("emailAddress") {
                    put("type", "string")
                    put("description", "Recipient address for compose_email.")
                }
                putJsonObject("subject") {
                    put("type", "string")
                    put("description", "Subject line for compose_email.")
                }
                putJsonObject("amount") {
                    put("type", "integer")
                    put("description", "Optional scroll distance in pixels for scroll_up / scroll_down.")
                }
            }
            putJsonArray("required") { add("type") }
        },
    )
}
