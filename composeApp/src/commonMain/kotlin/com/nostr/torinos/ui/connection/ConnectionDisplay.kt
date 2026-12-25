package com.nostr.torinos.ui.connection

/**
 * 点（アイコン）の大きさの倍率（docs/connection-map-design.md C10）。図を縮めると点の間も縮むので、
 * アイコンも[MIN_NODE_SCALE]まで一緒に小さくして重なりを減らす。拡大しても元の大きさより大きくはしない。
 */
internal fun connectionNodeScale(zoom: Float): Float = zoom.coerceIn(MIN_NODE_SCALE, 1f)

/**
 * 名前を出すか（C10）。[LABEL_MIN_ZOOM]より縮めたら隠す。中心の人と、選んだ人とその線の先の人は、縮めても出す。
 */
internal fun connectionShowsLabel(pubkey: String, zoom: Float, graph: ConnectionGraph, selected: String?): Boolean =
    zoom >= LABEL_MIN_ZOOM || pubkey == graph.root || connectionFocusPeople(graph, selected)?.contains(pubkey) == true

/**
 * 選んだ人のまわり（C21）。選んだ人と、その人と線でつながる人。選んでいなければ null（全員を同じに出す）。
 */
internal fun connectionFocusPeople(graph: ConnectionGraph, selected: String?): Set<String>? {
    if (selected == null) return null
    return buildSet {
        add(selected)
        graph.edges.forEach { edge ->
            if (edge.from == selected) add(edge.to)
            if (edge.to == selected) add(edge.from)
        }
    }
}

private const val MIN_NODE_SCALE = 0.55f
private const val LABEL_MIN_ZOOM = 0.75f

/**
 * 画面に収める点（C18・C21）。人を選んでいる間は、選んだ人とその線の先の人だけを収めて、まわりを読めるようにする。
 * 選んでいなければ全員。
 */
internal fun connectionFitPoints(
    positions: Map<String, LayoutPoint>,
    graph: ConnectionGraph,
    selected: String?,
): Collection<LayoutPoint> {
    val focus = connectionFocusPeople(graph, selected) ?: return positions.values
    return positions.filterKeys { it in focus }.values.ifEmpty { positions.values }
}
