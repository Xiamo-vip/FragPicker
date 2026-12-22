package com.fragpicker.android.feature.claims

import androidx.compose.runtime.*
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.failureMessage
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal data class ComparisonControl(val owner: Long, val id: Long, val revision: Long, val action: String, val price: String?) {
    init { require(owner > 0 && id > 0 && revision > 0 && action in setOf("cancel","resume"));require(action != "resume" || price?.matches(Regex("[a-f0-9]{64}")) == true) }
    fun body()=JSONObject().put("expectedRevision",revision).also { if(action == "resume") it.put("confirmed",true).put("pricingFingerprint",price) }
    fun saved()=body().put("owner",owner).put("id",id).put("action",action).toString()
    override fun toString()="ComparisonControl[id=$id,action=$action]"
    companion object { fun read(raw: String): ComparisonControl {
        require(raw.length <= 4096);val j=JSONObject(raw);val action=j.getString("action")
        if(action == "resume") require(j.get("confirmed") == true)
        return ComparisonControl(j.compareLong("owner"),j.compareLong("id"),j.compareLong("expectedRevision"),action,if(action == "resume") j.getString("pricingFingerprint") else null)
    } }
}

/** Lifecycle owners perform reads while STARTED; no constructor, restore or poll can write. */
internal class ComparisonJobState(val owner: Long,
    private val request: suspend (String,String,JSONObject?,String?) -> JSONObject,
    private val saved: () -> String?, private val save: (String?) -> Unit,
    private val recordReceipt: (ComparisonTask) -> Unit = {}) {
    init { require(owner > 0) }
    var preview by mutableStateOf<ComparisonPreview?>(null); private set
    var page by mutableStateOf<ComparisonPage?>(null); private set
    var selected by mutableStateOf<ComparisonDetail?>(null); private set
    var lastReceipt by mutableStateOf<ComparisonTask?>(null); private set
    var busy by mutableStateOf(false); private set
    var writing by mutableStateOf(false); private set
    var previewFresh by mutableStateOf(false); private set
    var detailFresh by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    val unresolved get()=saved() != null
    val pendingCreate get()=saved()?.let { raw -> runCatching { ComparisonCommand.read(raw).also { require(it.owner == owner) } }.getOrNull() }
    val pendingControl get()=saved()?.let { raw -> runCatching { ComparisonControl.read(raw).also { require(it.owner == owner) } }.getOrNull() }
    private fun failure(e: Exception) {
        previewFresh=false;detailFresh=false
        if(e is AuthApiFailure && e.status in setOf(401,403)) { preview=null;page=null;selected=null;lastReceipt=null }
        if(e is AuthApiFailure && e.status == 404) { selected=null;lastReceipt=null }
        error=when {
            e is ComparisonJournalFailure -> "本地核对记录保存失败，请检查存储空间；不会自动重试。"
            e is AuthApiFailure && e.status == 409 -> "输入、计价或任务版本已变化，请重新读取核对。"
            e is AuthApiFailure && e.code == "MANUAL_COMPARISON_DISABLED" -> "主动比较尚未开启；已有结果仍可读取。"
            else -> failureMessage(e)
        }
    }
    fun invalidatePreview() { preview=null;previewFresh=false;notice=null }
    fun paused() { previewFresh=false;detailFresh=false }
    fun abandon() { if(!writing) { save(null);notice="已放弃本地核对；不撤销服务器任务或已发生费用。" } }
    suspend fun preview(ids: List<Long>) {
        if(busy || writing || unresolved) return
        val chosen=selectedVideos(ids.distinct().sorted());busy=true;previewFresh=false;error=null;preview=null
        try { val result=ComparisonPreview.read(request("POST","/api/v1/claims/compare/preview",JSONObject().put("fragmentIds",JSONArray(chosen)),null),chosen)
            currentCoroutineContext().ensureActive();preview=result;previewFresh=true
        } catch(e: CancellationException) { throw e } catch(e: Exception) { failure(e) } finally { busy=false }
    }
    fun confirmation(): ComparisonCommand? = preview?.takeIf { previewFresh && !busy && !writing && !unresolved && it.canSubmit }?.let { ComparisonCommand.confirmed(owner,it) }
    suspend fun submit(command: ComparisonCommand, retry: Boolean = false) {
        if(busy || writing) return
        val p=preview
        if(command.owner != owner || if(retry) pendingCreate != command else unresolved || !previewFresh || p == null || !p.canSubmit || p.input.videos != command.videos || p.fingerprint != command.inputHash || p.budget.quote.fingerprint != command.priceHash) {
            error="确认已失效；请重新预览，或手动核对原请求。";return
        }
        // This record must be stored before a cancellable network call starts.
        save(command.saved());writing=true;previewFresh=false;detailFresh=false;error=null
        try {
            val task=ComparisonTask.read(request("POST",COMPARE_JOBS,command.body(),command.key));require(task.videos == command.videos)
            currentCoroutineContext().ensureActive();recordReceipt(task);save(null);lastReceipt=task;selected=null;notice="比较任务已提交；关闭页面不会取消服务器任务。"
            // Receipt is known, but detail may fail. Never retain a create record after a confirmed receipt.
            readDetail(task.id)
        } catch(e: CancellationException) { throw e } catch(e: Exception) {
            if(e is AuthApiFailure && e.status in setOf(400,403,404,409,429) || e is AuthApiFailure && e.code == "MANUAL_COMPARISON_DISABLED") save(null)
            failure(e)
        } finally { writing=false }
    }
    suspend fun load(more: Boolean = false) {
        if(busy || writing) return
        val after=if(more) page?.next ?: return else 0L;busy=true;error=null
        try { val result=ComparisonPage.read(request("GET","$COMPARE_JOBS?after=$after&limit=20",null,null),after)
            currentCoroutineContext().ensureActive();page=if(more) result.copy(items=page!!.items+result.items) else result
        } catch(e: CancellationException) { throw e } catch(e: Exception) { failure(e) } finally { busy=false }
    }
    private suspend fun readDetail(id: Long) {
        val result=ComparisonDetail.read(request("GET","$COMPARE_JOBS/$id",null,null),id)
        currentCoroutineContext().ensureActive();recordReceipt(result.task);selected=result;lastReceipt=result.task;detailFresh=true
    }
    suspend fun open(id: Long) {
        require(id > 0);if(busy || writing) return;busy=true;detailFresh=false;error=null
        try { readDetail(id) } catch(e: CancellationException) { throw e } catch(e: Exception) { failure(e) } finally { busy=false }
    }
    /** Caller schedules this only while foreground. It can never enqueue/resume/cancel. */
    suspend fun poll() { selected?.task?.takeIf { it.active }?.let { open(it.id) } }
    private fun resumeAllowed(task: ComparisonTask, price: String?): Boolean = task.resumable && selected?.current == true &&
        (task.call == "RESPONSE_SAVED" || previewFresh && preview?.input?.videos == task.videos && preview?.budget?.quote?.fingerprint == price && preview?.budget?.quote?.providerEnabled == true)
    fun control(action: String, price: String? = null): ComparisonControl? {
        val task=selected?.task ?: return null
        if(!detailFresh || busy || writing || unresolved || task.state == "SUCCEEDED" || action == "resume" && !resumeAllowed(task,price)) return null
        return runCatching { ComparisonControl(owner,task.id,task.revision,action,price) }.getOrNull()
    }
    suspend fun change(command: ComparisonControl) {
        if(busy || writing) return
        val task=selected?.task
        if(command.owner != owner || unresolved || !detailFresh || task?.id != command.id || task.revision != command.revision || command.action == "resume" && !resumeAllowed(task,command.price)) {
            error="任务已变化，请重新读取并确认。";return
        }
        save(command.saved());writing=true;detailFresh=false;error=null
        try {
            val result=ComparisonTask.read(request("POST","$COMPARE_JOBS/${command.id}/${command.action}",command.body(),null));require(result.id == command.id && result.videos == task.videos && result.revision >= command.revision)
            require(if(command.action == "cancel") result.state == "CANCELLED" else result.state == "PENDING")
            currentCoroutineContext().ensureActive();recordReceipt(result);save(null);lastReceipt=result;selected=null;notice="任务状态已更新。";readDetail(result.id)
        } catch(e: CancellationException) { throw e } catch(e: Exception) {
            if(e is AuthApiFailure && e.status in setOf(400,403,404,409)) save(null)
            failure(e)
        } finally { writing=false }
    }
    /** Uncertain controls are reconciled by GET only; never replay a resume after a lost acknowledgement. */
    suspend fun reconcileControl() {
        val command=pendingControl ?: return;if(busy || writing) return;busy=true;detailFresh=false;error=null
        try {
            readDetail(command.id);val task=selected!!.task
            when {
                command.action == "cancel" && task.state == "CANCELLED" -> { save(null);notice="已读取服务器，取消已生效。" }
                task.revision > command.revision -> { save(null);notice="服务器任务已有进展；请核对当前状态，不重发原控制。" }
                else -> notice="尚未确认控制结果。可继续读取，或仅放弃本地核对；不会自动重试。"
            }
        } catch(e: CancellationException) { throw e } catch(e: Exception) {
            if(e is AuthApiFailure && e.status == 404) save(null)
            failure(e)
        } finally { busy=false }
    }
}
