package me.rerere.rikkahub.di

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.HttpHeaders
import io.pebbletemplates.pebble.PebbleEngine
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.ProviderManager
import me.rerere.common.http.AcceptLanguageBuilder
import me.rerere.mediagen.provider.MediaGenerationManager
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.data.ai.AIRequestInterceptor
import me.rerere.rikkahub.data.ai.ConversationMetaGenerator
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.MemoryConsolidator
import me.rerere.rikkahub.data.ai.RequestLoggingInterceptor
import me.rerere.rikkahub.data.ai.TranslationHandler
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.ai.account.ProviderAccountManager
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.transformers.AssistantTemplateLoader
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import me.rerere.rikkahub.data.db.fts.MessageFtsManager
import me.rerere.rikkahub.data.remote.ModelsDevUpdater
import me.rerere.rikkahub.data.remote.NetDiagnostics
import me.rerere.rikkahub.data.remote.PreferenceDns
import me.rerere.rikkahub.data.remote.RemoteFileStore
import me.rerere.rikkahub.data.remote.RikkaHubAPI
import me.rerere.rikkahub.data.remote.SettingsProxyAuthenticator
import me.rerere.rikkahub.data.remote.SettingsProxySelector
import me.rerere.rikkahub.data.remote.SettingsSocks5Authenticator
import me.rerere.rikkahub.data.remote.SponsorAPI
import me.rerere.rikkahub.data.sync.BackupManager
import me.rerere.rikkahub.data.sync.S3Sync
import me.rerere.rikkahub.data.sync.webdav.WebDavSync
import me.rerere.rikkahub.service.memoryDreamKeepAlive
import me.rerere.search.SearchService
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.koin.core.qualifier.named
import org.koin.dsl.module
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

val dataSourceModule = module {
    single {
        SettingsStore(context = get(), scope = get())
    }

    single {
        val context: Context = get()
        AppDatabaseFactory.create(context)
    }

    single {
        AssistantTemplateLoader(settingsStore = get())
    }

    single {
        val engine = PebbleEngine.Builder()
            .loader(get<AssistantTemplateLoader>())
            .defaultLocale(Locale.getDefault())
            .autoEscaping(false)
            .build()
        // 消息模板按助手 ID 缓存，内容取自设置，设置变了就让已编译的模板失效
        val settingsStore = get<SettingsStore>()
        get<AppScope>().launch {
            settingsStore.settingsFlow.collect { engine.templateCache.invalidateAll() }
        }
        engine
    }

    single { TemplateTransformer(engine = get(), settingsStore = get()) }

    single {
        get<AppDatabase>().conversationDao()
    }

    single {
        get<AppDatabase>().memoryDao()
    }

    single {
        get<AppDatabase>().memoryConsolidationDao()
    }

    single {
        get<AppDatabase>().genMediaDao()
    }

    single {
        get<AppDatabase>().messageNodeDao()
    }

    single {
        get<AppDatabase>().managedFileDao()
    }

    single {
        get<AppDatabase>().favoriteDao()
    }

    single {
        get<AppDatabase>().workspaceDao()
    }

    single {
        get<AppDatabase>().folderDao()
    }

    single {
        get<AppDatabase>().mediaCreationDao()
    }

    single {
        get<AppDatabase>().translationHistoryDao()
    }

    single {
        get<AppDatabase>().usageRecordDao()
    }

    single {
        UsageRecorder(dao = get(), scope = get<AppScope>())
    }

    single {
        MessageFtsManager(get())
    }

    single { McpManager(settingsStore = get(), appScope = get(), filesManager = get()) }

    single {
        MemoryConsolidator(
            providerManager = get(),
            usageRecorder = get(),
            memoryRepository = get(),
            conversationRepo = get(),
            consolidationDao = get(),
            settingsStore = get(),
        )
    }

    single {
        MemoryConsolidationScheduler(
            scope = get<AppScope>(),
            worker = get<MemoryConsolidator>(),
            keepAlive = memoryDreamKeepAlive(get<Context>()),
            isAppVisible = { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        )
    }

    single {
        TranslationHandler(providerManager = get(), usageRecorder = get())
    }

    single {
        ConversationMetaGenerator(context = get(), providerManager = get(), usageRecorder = get())
    }

    single<OkHttpClient> {
        val settingsStore: SettingsStore = get()
        val context: Context = get()
        val acceptLang = AcceptLanguageBuilder.fromAndroid(context)
            .build()
        java.net.Authenticator.setDefault(SettingsSocks5Authenticator(settingsStore))
        val initialNetworkSetting = settingsStore.settingsFlow.value.networkSetting
        val appliedProxySetting = AtomicReference(
            Triple(
                initialNetworkSetting.proxyUrl,
                initialNetworkSetting.proxyUsername,
                initialNetworkSetting.proxyPassword,
            )
        )
        lateinit var client: OkHttpClient
        client = baseClientBuilder(settingsStore, acceptLang) { current ->
            // 代理设置变化时清空连接池，避免旧的（可能已半开的）连接被复用
            if (appliedProxySetting.getAndSet(current) != current) {
                client.connectionPool.evictAll()
            }
        }
            // 聊天/流式请求：有界超时，让「静默死掉的连接」在可预期的时间内失败，而不是一直转圈。
            //
            // 为什么 readTimeout 是 180s 而不是总时长：OkHttp 的 readTimeout 语义是「两次读之间的最大
            // 间隔」，不是整个请求的总时长。流式输出只要服务端持续吐字（哪怕很久），每次读的间隔都远小于
            // 180s，所以长回答 / 长思考都不会被切断；反之连接已经半开（切后台、换网络后 socket 已死但本地
            // 未感知）时，读会在 180s 内抛 SocketTimeoutException，上层可以重试或报错，不会无限等待。
            // 刻意**不加** callTimeout：它限制的是整个调用的总时长，会把正常的超长流式输出也掐断。
            //
            // 非流式请求（assistant 关掉流式输出、后台整理记忆等）要等服务端把整段内容生成完才回包，
            // 整个生成时长都会算进「等首字节」，180s 会掐断长输出。这类调用在 ai 模块里通过
            // OkHttpClient.forNonStreaming() 派生出读超时 10 分钟的 client，不共用这里的 180s。
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // 连接池闲置寿命压到 60 秒，短于路径上中间设备的 idle timeout。
            //
            // OkHttp 默认是 5 分钟，源码注释写明那是「为降低延迟」调的，不是为正确性。
            // 代价是池子留得比某些网络设备记得更久：一条连接闲置太久后，NAT / 防火墙 / AP 可能已经把
            // 它的状态丢掉，而且不会发 FIN/RST，本地 socket 仍然显示 ESTABLISHED。于是下一次复用它时
            // 请求写进空气，一个字节都收不到，只能干等 readTimeout（这里 180 秒）才失败——表现为
            // 「发出去一直没反应，杀后台重开才好」。
            //
            // 实测复现过：两条请求之间空闲 144 秒，复用（reused=true）后 180 秒零响应；
            // 立刻新建连接则 1.5 秒就收到首字节。留 60 秒就能让这类连接在后台被回收，
            // 下次请求自然重新握手（实测新连接约 0.6 秒）。
            .connectionPool(
                ConnectionPool(
                    maxIdleConnections = 5,
                    keepAliveDuration = 60,
                    timeUnit = TimeUnit.SECONDS,
                )
            )
            .loggingInterceptors()
            .eventListenerFactory(NetDiagnostics.factoryFor { client })
            .build()
        client.also { SearchService.init(it, get()) }
    }

    // 额度查询专用 client：独立的 Dispatcher 和连接池，短 callTimeout。
    // 这样即使切后台时额度查询请求僵死，也占不到聊天请求的 per-host 并发名额、污染不了聊天的连接池，
    // 从而不会拖累同一供应商的聊天请求（表现为「发消息没反应」）。
    single<OkHttpClient>(named(QUOTA_CLIENT_NAME)) {
        val settingsStore: SettingsStore = get()
        val context: Context = get()
        val acceptLang = AcceptLanguageBuilder.fromAndroid(context)
            .build()
        val initialNetworkSetting = settingsStore.settingsFlow.value.networkSetting
        val appliedProxySetting = AtomicReference(
            Triple(
                initialNetworkSetting.proxyUrl,
                initialNetworkSetting.proxyUsername,
                initialNetworkSetting.proxyPassword,
            )
        )
        lateinit var client: OkHttpClient
        client = baseClientBuilder(settingsStore, acceptLang) { current ->
            if (appliedProxySetting.getAndSet(current) != current) {
                client.connectionPool.evictAll()
            }
        }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .connectionPool(
                ConnectionPool(
                    maxIdleConnections = 4,
                    keepAliveDuration = 30,
                    timeUnit = TimeUnit.SECONDS,
                )
            )
            .loggingInterceptors()
            .eventListenerFactory(NetDiagnostics.factoryFor { client })
            .build()
        client
    }

    single {
        SponsorAPI.create(get())
    }

    single {
        ModelsDevUpdater(context = get(), client = get())
    }

    single {
        ProviderAccountManager(
            settingsStore = get(),
            appScope = get(),
            client = get(),
        )
    }

    single {
        ProviderManager(
            client = get(),
            quotaClient = get(named(QUOTA_CLIENT_NAME)),
            context = get(),
            accountCredentials = get<ProviderAccountManager>(),
        )
    }

    single { BackupManager(context = get(), database = get(), settingsStore = get(), json = get()) }

    single {
        WebDavSync(
            backupManager = get(),
            context = get(),
            httpClient = get()
        )
    }

    single<HttpClient> {
        HttpClient(OkHttp) {
            engine {
                config {
                    connectTimeout(20, TimeUnit.SECONDS)
                    readTimeout(10, TimeUnit.MINUTES)
                    writeTimeout(120, TimeUnit.SECONDS)
                    followSslRedirects(true)
                    followRedirects(true)
                    retryOnConnectionFailure(true)
                }
            }
        }
    }

    single {
        S3Sync(
            backupManager = get(),
            context = get(),
            httpClient = get()
        )
    }

    single {
        RemoteFileStore(
            settingsStore = get(),
            httpClient = get(),
            scope = get<AppScope>()
        )
    }

    single {
        MediaGenerationManager(client = get())
    }

    single<Retrofit> {
        Retrofit.Builder()
            .baseUrl("https://api.rikka-ai.com")
            .addConverterFactory(get<Json>().asConverterFactory("application/json; charset=UTF8".toMediaType()))
            .build()
    }

    single<RikkaHubAPI> {
        get<Retrofit>().create(RikkaHubAPI::class.java)
    }
}

const val QUOTA_CLIENT_NAME = "quotaOkHttpClient"

/**
 * 两个 OkHttpClient（聊天用和额度查询用）共用的基础配置：代理、Accept-Language、User-Agent、
 * Content-Type 规范化、日志。代理变化时通过 [onProxySettingsChanged] 让调用方清空各自的连接池。
 *
 * 调用方在此基础上再设置超时、Dispatcher、ConnectionPool 等差异项。
 */
private fun baseClientBuilder(
    settingsStore: SettingsStore,
    acceptLang: String,
    onProxySettingsChanged: (Triple<String, String, String>) -> Unit,
): OkHttpClient.Builder = OkHttpClient.Builder()
    .proxySelector(SettingsProxySelector(settingsStore))
    .proxyAuthenticator(SettingsProxyAuthenticator(settingsStore))
    // 设置开启时只解析出 IPv4 地址。不做「IPv4 排前面」这种排序干预——
    // OkHttp 5.x 的 Happy Eyeballs 会重新把 IPv6 排到前面，排序无效，只有过滤生效
    .dns(PreferenceDns(settingsStore))
    .followSslRedirects(true)
    .followRedirects(true)
    .addInterceptor { chain ->
        val networkSetting = settingsStore.settingsFlow.value.networkSetting
        onProxySettingsChanged(
            Triple(networkSetting.proxyUrl, networkSetting.proxyUsername, networkSetting.proxyPassword)
        )

        val originalRequest = chain.request()
        val requestBuilder = originalRequest.newBuilder()
            .addHeader(HttpHeaders.AcceptLanguage, acceptLang)

        if (originalRequest.header(HttpHeaders.UserAgent) == null) {
            val userAgent = settingsStore.settingsFlow.value.networkSetting.userAgent
                .trim()
                .ifEmpty { "RikkaHub-Android/${BuildConfig.VERSION_NAME}" }
            requestBuilder.addHeader(HttpHeaders.UserAgent, userAgent)
        }

        chain.proceed(requestBuilder.build())
    }
    .addNetworkInterceptor { chain ->
        val request = chain.request()
        val contentTypeHeader = request.header("Content-Type")
        if (
            contentTypeHeader != null &&
            contentTypeHeader.contains(";") &&
            contentTypeHeader.substringBefore(";").trim().equals("application/json", ignoreCase = true)
        ) {
            chain.proceed(
                request.newBuilder()
                    .header("Content-Type", contentTypeHeader.substringBefore(";").trim())
                    .build()
            )
        } else {
            chain.proceed(request)
        }
    }

/** AI 请求相关的拦截器：请求日志、AI 标记、HEADERS 级别日志 */
private fun OkHttpClient.Builder.loggingInterceptors(): OkHttpClient.Builder = this
    .addNetworkInterceptor(RequestLoggingInterceptor())
    .addInterceptor(AIRequestInterceptor())
    .addInterceptor(HttpLoggingInterceptor().apply {
        redactHeader("Proxy-Authorization")
        level = HttpLoggingInterceptor.Level.HEADERS
    })
