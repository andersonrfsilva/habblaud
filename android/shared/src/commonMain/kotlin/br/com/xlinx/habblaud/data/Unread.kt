package br.com.xlinx.habblaud.data

/** Respostas do agente que chegaram depois da última vez que a conversa foi lida (relógio do servidor). */
fun unreadCount(replies: List<Long>, seenAt: Long?): Int = if (seenAt == null) 0 else replies.count { it > seenAt }

/**
 * Marcas de lido depois de um snapshot: conversa vista pela primeira vez começa lida até agora (o que já existia não
 * vira não lido de uma vez); a aberta na tela fica lida até agora. Devolve null quando nada mudou.
 */
fun updatedSeen(seen: Map<String, Long>, ids: List<String>, openId: String?, now: Long): Map<String, Long>? {
    val next = seen.toMutableMap()
    for (id in ids) if (id !in next) next[id] = now
    if (openId != null && (next[openId] ?: 0) < now) next[openId] = now
    return next.takeIf { it != seen }
}

/** Tela principal: a conversa com a resposta mais nova no topo; sem resposta conhecida, vale o último evento. */
fun byLastMessage(sessions: List<SessionItem>): List<SessionItem> = sessions.sortedByDescending { it.replies.lastOrNull() ?: it.lastAt ?: 0L }

internal fun markedSessions(
    sessions: List<SessionItem>,
    marks: Map<SessionKey, SessionMarks>,
    recent: Boolean,
    query: String,
    favoritesOnly: Boolean,
    /** Sessões em que a busca do servidor achou a frase nos prompts ou respostas. */
    searchHits: Set<SessionKey> = emptySet(),
): List<SessionItem> = byLastMessage(sessions.filter { item ->
    (recent || item.agentId != null) && (!favoritesOnly || marks[item.key]?.favorite == true) &&
        (item.key in searchHits || listOfNotNull(item.title, item.characterName, item.agentName, item.project, item.key.provider, item.key.account)
            .any { it.contains(query, true) })
}).sortedByDescending { marks[it.key]?.pinned == true }

fun mergeSessions(states: Map<String, ReadingState>, filter: String?): List<SessionItem> =
    states.filterKeys { filter == null || it == filter }.values.flatMap { it.sessions }

fun serverLabel(origin: String): String {
    val url = io.ktor.http.Url(origin)
    val host = if (url.host.contains(':')) "[${url.host}]" else url.host
    return host + if (url.port == url.protocol.defaultPort) "" else ":${url.port}"
}
