package com.galaxyrio.gracelauncher.feed

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.galaxyrio.gracelauncher.feed.data.FeedAccount
import com.galaxyrio.gracelauncher.feed.data.FeedException
import com.galaxyrio.gracelauncher.feed.data.FeedRepository
import com.galaxyrio.gracelauncher.feed.data.FeedSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException

internal data class Feedback(val id: Int, val importedFeeds: Int? = null)

internal enum class Page { Home, Accounts, Account, Subscriptions, Appearance, Language, About }
internal enum class Prompt { Local, Fresh, Reader, Rename, Interval, Retention, Clear, Delete, AddFeed, RemoveFeed }

internal fun errorString(code: String?) = when (code) {
    "auth" -> R.string.err_auth
    "network" -> R.string.err_network
    "format" -> R.string.err_format
    "partial" -> R.string.err_partial
    "invalid_url" -> R.string.err_url
    "duplicate" -> R.string.err_duplicate
    else -> R.string.err_storage
}

/** Owns pending edits and operations through activity recreation. Credentials never enter saved state. */
internal class FeedSettingsModel(app: Application, private val state: SavedStateHandle) : AndroidViewModel(app) {
    private val repository = FeedRepository(app)
    var page by mutableStateOf(state.get<String>("page")?.let(Page::valueOf) ?: Page.Home)
        private set
    var prompt by mutableStateOf(state.get<String>("prompt")?.let(Prompt::valueOf))
        private set
    var accounts by mutableStateOf<List<FeedAccount>?>(null)
        private set
    var subscriptions by mutableStateOf<List<FeedSubscription>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var inputError by mutableStateOf<Int?>(null)
        private set
    var message by mutableStateOf<Feedback?>(null)
        private set

    private var accountId by mutableStateOf(state.get<Long>("id"))
    val account get() = accounts?.firstOrNull { it.id == accountId }
    val removal get() = subscriptions.firstOrNull { it.id == state.get<Long>("source") }

    fun navigate(destination: Page) {
        state["page"] = destination.name
        page = destination
        show(null)
    }

    fun openAccount(id: Long) {
        accountId = id
        state["id"] = id
        navigate(Page.Account)
    }

    fun show(value: Prompt?, sourceId: Long? = null) {
        state["source"] = sourceId
        state["prompt"] = value?.name
        prompt = value
        inputError = null
    }

    fun dismissMessage() { message = null }

    fun feedback(id: Int, importedFeeds: Int? = null) {
        message = Feedback(id, importedFeeds)
    }

    private suspend fun reload() {
        accounts = repository.accounts()
        if (page == Page.Account || page == Page.Subscriptions) {
            if (account == null) navigate(Page.Accounts)
        }
        subscriptions = if (page == Page.Subscriptions) {
            repository.subscriptions(checkNotNull(accountId))
        } else emptyList()
        failed = false
    }

    fun refresh() {
        if (!state.contains("fileAccount")) perform(dismissPrompt = false) { }
    }

    private fun perform(dismissPrompt: Boolean = true, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        val initialPrompt = prompt
        viewModelScope.launch {
            try {
                action()
                if (dismissPrompt && initialPrompt != null && initialPrompt == prompt) show(null)
                reload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val error = errorString((e as? FeedException)?.code)
                if (initialPrompt != null && initialPrompt == prompt) inputError = error
                else feedback(error)
                failed = accounts == null
            } finally {
                busy = false
            }
        }
    }

    fun add(type: Prompt, name: String, url: String, username: String, password: String) = perform {
        val newId = when (type) {
            Prompt.Local -> repository.addLocal(name.trim())
            else -> repository.addRemote(name.trim(), url.trim(), username.trim(), password, type == Prompt.Fresh)
        }
        if (prompt == type) openAccount(newId)
    }

    fun update(account: FeedAccount) = perform { repository.saveSettings(account) }

    fun sync(id: Long) = perform {
        try {
            repository.sync(id)
            val error = repository.accounts().find { it.id == id }?.lastError
            feedback(if (error == null) R.string.sync_done else errorString(error))
        } catch (e: FeedException) {
            // Also reload the counts and status when only part of a sync succeeded.
            feedback(errorString(e.code))
        } catch (_: IOException) {
            feedback(R.string.err_network)
        }
    }

    fun clear(id: Long) = perform {
        repository.clear(id)
        feedback(R.string.clear_done)
    }

    fun delete(id: Long) = perform {
        repository.delete(id)
        if (accountId == id && page == Page.Account) navigate(Page.Accounts)
        feedback(R.string.delete_done)
    }

    fun openSubscriptions() {
        navigate(Page.Subscriptions)
        refresh()
    }

    fun addFeed(id: Long, url: String) = perform { repository.addSubscription(id, url.trim()) }
    fun removeFeed(id: Long, sourceId: Long) = perform { repository.removeSubscription(id, sourceId) }

    // The document picker may outlive this Activity. Remember which account started the request.
    fun prepareFile(id: Long) { state["fileAccount"] = id }

    fun onFileChosen(uri: Uri?, importing: Boolean) {
        val id = state.remove<Long>("fileAccount") ?: return
        if (uri == null) {
            refresh()
            return
        }
        perform {
            if (importing) {
                feedback(R.string.import_done, repository.importOpml(id, uri))
            } else {
                repository.exportOpml(id, uri)
                feedback(R.string.export_done)
            }
        }
    }
}
