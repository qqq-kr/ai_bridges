package app.geminibridge.a11y

interface UiNode {
    val text: String?
    val desc: String?
    val viewId: String?
    val clickable: Boolean
    val editable: Boolean get() = false
    val className: String? get() = null
    val parent: UiNode?
    val children: List<UiNode>
}
