package app.yinyu.core.data

import okhttp3.Credentials
import okhttp3.Request

internal object WebDavAuth {
    fun headers(source: SourceEntity, secret: String, custom: String = ""): Map<String, String> {
        val result = linkedMapOf<String, String>()
        when (source.authType) {
            "basic" -> source.username?.let {
                result["Authorization"] = Credentials.basic(it, secret, Charsets.UTF_8)
            }
            "bearer" -> if (secret.isNotBlank()) result["Authorization"] = "Bearer $secret"
            "cookie" -> if (secret.isNotBlank()) result["Cookie"] = secret
            "anonymous", "custom" -> Unit
            else -> error("不支持的 WebDAV 登录方式")
        }
        custom.lineSequence().map(String::trim).filter(String::isNotBlank).forEach { line ->
            val colon = line.indexOf(':')
            require(colon > 0) { "自定义 Header 格式应为：名称: 值" }
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            require(name.matches(Regex("[A-Za-z0-9-]+")) && value.isNotBlank() &&
                '\r' !in value && '\n' !in value && name.lowercase() !in
                setOf("host", "range", "content-length", "content-type", "depth", "if")) {
                "自定义 Header 包含不允许的名称或值"
            }
            result[name] = value
        }
        return result
    }

    fun apply(builder: Request.Builder, headers: Map<String, String>): Request.Builder = builder.apply {
        headers.forEach { (name, value) -> header(name, value) }
    }
}
