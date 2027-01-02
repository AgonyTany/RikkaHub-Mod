package me.rerere.mod

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.Access

/** A batch result belongs to the source and catalog generation that started it. */
internal data class MarketBatchSummary(val repo:String,val revision:Int,val done:Int,val total:Int) {
    fun current(selected:String,generation:Int)=if(repo==selected && revision==generation) "$done / $total" else null
}

/** Preserve a current failure, but do not publish one from an obsolete market operation. */
internal fun marketFailureForGeneration(previous:Boolean,selected:String,generation:Int,operationRepo:String,operationRevision:Int)=
    previous || (selected==operationRepo && generation==operationRevision)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MarketPage(state:LibraryState,initial:String,back:()->Unit,custom:Marketplace?=null, library:PluginLibrary?=null,
                        download:(Listing)->ByteArray={it.download()},
                        sourceEdit:(Marketplace,MarketSourceEdit)->MarketSourcesSnapshot={market,action->market.editSource(action)},
                        install:(Listing,ByteArray)->Unit) {
    val app=LocalContext.current.applicationContext
    val catalog=remember { custom ?: Marketplace(File(app.filesDir,"mod-market")) }
    val scope=rememberCoroutineScope()
    val sourceChanges=remember(catalog) {Mutex()}
    var sourceSnapshot by remember {mutableStateOf(MarketSourcesSnapshot())}
    val sources=sourceSnapshot.values
    var repo by remember { mutableStateOf(initial) }
    var loaded by remember { mutableStateOf<MarketCatalogSnapshot?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var intent by remember {mutableLongStateOf(0L)}
    val data=loaded?.current(repo,revision)
    var listing by remember { mutableStateOf<Listing?>(null) }
    var edit by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<Category?>(null) }
    var pending by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<List<Listing>>(emptyList()) }
    var summary by remember { mutableStateOf<MarketBatchSummary?>(null) }
    var failed by remember { mutableStateOf(false) }
    val selected=listing?.takeIf {it.repo==repo && data?.listings?.contains(it)==true}
    // Search, category, and other UI state do not change update eligibility.
    val updates=remember(catalog,state.rows,repo,revision,data) { data?.let { catalog.updateList(state,repo,it) }.orEmpty() }
    if(review.isNotEmpty() && library!=null) {
        val batch=review
        me.rerere.ui.components.RikkaConfirmDialog(true,stringResource(R.string.market_batch),stringResource(R.string.mod_confirm),stringResource(R.string.mod_cancel),
            onConfirm={
                val batchRepo=repo;val batchRevision=revision
                review=emptyList();pending=true;failed=false;summary=null
                scope.launch {
                    var done=0
                    try {
                        for(item in batch) {
                            try {
                                withContext(Dispatchers.IO) {
                                    val verified=item.verified(download(item))
                                    ensureActive()
                                    library.install(verified,item.repo,item.spec.id,catalog=true)
                                }
                                done++
                            } catch (e:CancellationException) {throw e} catch (_:Exception) {
                                failed=marketFailureForGeneration(failed,repo,revision,batchRepo,batchRevision)
                            }
                        }
                    } finally {
                        pending=false
                        if(repo==batchRepo && revision==batchRevision) summary=MarketBatchSummary(batchRepo,batchRevision,done,batch.size)
                    }
                }
            },onDismiss={review=emptyList()}) {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(repo);Text(stringResource(R.string.mod_notice))
                for(item in batch) {
                    Text(item.spec.name+" · "+item.spec.version,style=MaterialTheme.typography.titleMedium)
                    Text(item.changes)
                    val previous=state.rows.singleOrNull {it.spec.id==item.spec.id}?.spec?.permissions.orEmpty()
                    val added=item.spec.permissions-previous.toSet()
                    if(added.isNotEmpty()) Text(stringResource(R.string.mod_changes)+": "+Access.entries.filter { it.key in added }.map { permissionName(it) }.joinToString(),color=MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    fun selectRepo(value:String) {
        val current=sourceSnapshot.canonical(value) ?: return
        repo=current;listing=null;review=emptyList();summary=null;failed=false;revision++
    }
    fun publishSources(next:MarketSourcesSnapshot) {
        val current=sourceSnapshot.accept(next)
        if(current===sourceSnapshot) return
        sourceSnapshot=current
        val available=current.canonical(repo) ?: Marketplace.DEFAULT
        if(available!=repo) selectRepo(available)
    }
    fun leave() {
        intent++
        when {edit->edit=false;listing!=null->listing=null;else->back()}
    }
    BackHandler {leave()}
    fun change(action:MarketSourceEdit) {
        val token=++intent
        scope.launch {
            // Serialize both the edit and its publication. Do not compute against visible sources.
            sourceChanges.withLock {
                try {
                    val result=withContext(Dispatchers.IO) {sourceEdit(catalog,action)}
                    publishSources(result)
                    if(token==intent) {
                        val target=if(action is MarketSourceEdit.Add) sourceSnapshot.canonical(action.value) else sourceSnapshot.canonical(repo)
                        if(target==null) {failed=true;return@withLock}
                        selectRepo(target);edit=false;address="";failed=false
                    }
                } catch(e:CancellationException) {throw e} catch(_:Exception) {
                    if(token==intent) failed=true
                }
            }
        }
    }
    LaunchedEffect(repo,revision) {
        val target=repo;val generation=revision
        loaded=null;failed=false
        try {
            publishSources(withContext(Dispatchers.IO) {catalog.sourceSnapshot()})
            if(repo!=target || revision!=generation) return@LaunchedEffect
            val result=withContext(Dispatchers.IO) {catalog.load(target)}
            if(repo==target && revision==generation) loaded=MarketCatalogSnapshot(target,generation,result)
        } catch(e:CancellationException) {throw e} catch(_:Exception) {
            if(repo==target && revision==generation) failed=true
        }
    }
    Scaffold(topBar={TopAppBar(title={Text(stringResource(if(edit) R.string.market_sources else R.string.market_title))},
        navigationIcon={PluginBack {leave()}},actions={
            if(!edit && selected==null && !pending) TextButton(onClick={intent++;edit=true},modifier=Modifier.testTag("sources")) {Text(stringResource(R.string.market_sources))}
        })}) { padding ->
        key(edit,repo,selected) {LazyColumn(Modifier.fillMaxSize().padding(padding),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(pending || (!edit && data==null && !failed)) item {LinearProgressIndicator(Modifier.fillMaxWidth())}
            if(failed) item {Text(stringResource(R.string.market_error),color=MaterialTheme.colorScheme.error)}
            if(edit) {
                item {Text(stringResource(R.string.market_hint),style=MaterialTheme.typography.bodyMedium)}
                items(sources,key={it}) { origin ->
                    Card(modifier=Modifier.fillMaxWidth().testTag("market-source:$origin"),onClick={
                        intent++;selectRepo(origin);edit=false
                    }) {
                        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                            Text(origin,Modifier.weight(1f),color=if(origin==repo) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                            if(origin!=Marketplace.DEFAULT) TextButton(onClick={change(MarketSourceEdit.Remove(origin))},modifier=Modifier.testTag("market-remove:$origin")) { Text(stringResource(R.string.market_remove)) }
                        }
                    }
                }
                item {OutlinedTextField(address,{intent++;address=it},Modifier.fillMaxWidth().testTag("source-address"),placeholder={Text("owner/repo")},singleLine=true)}
                item {Button(onClick={val value=runCatching {Marketplace.source(address)}.getOrNull()
                    if(value==null) {intent++;failed=true} else change(MarketSourceEdit.Add(value))
                },modifier=Modifier.testTag("source-add")) {Text(stringResource(R.string.market_add))}}
            } else if(selected!=null) {
                val spec=selected.spec
                val old=state.rows.find {it.spec.id==spec.id}
                val allowed=selected.canInstallFromDetails(old,updates)
                val label=when {
                    !selected.compatible -> R.string.market_incompatible
                    old==null -> R.string.mod_install
                    old.version.origin!=repo -> R.string.market_other
                    old.version.pinned -> R.string.mod_pinned
                    allowed -> R.string.market_update
                    data?.cached==true && old.version.catalog && !PluginManifest.meets(old.spec.version,spec.version) -> R.string.market_cached
                    else -> R.string.market_installed
                }
                item {Text(spec.name,style=MaterialTheme.typography.headlineSmall);Text("${selected.author} · ${spec.version}");Text(repo,style=MaterialTheme.typography.bodySmall)}
                item {Text(spec.description.orEmpty())}
                item {Card(Modifier.fillMaxWidth()) {Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.mod_permissions),style=MaterialTheme.typography.titleMedium)
                    spec.permissions.forEach { key -> val access=Access.entries.find {it.key==key}; Text(if(access==null) key else permissionName(access)) }
                    Text("SDK ${spec.api} · ${spec.id}",style=MaterialTheme.typography.bodySmall)
                    if(spec.dependencies.isNotEmpty()) Text(stringResource(R.string.mod_requires)+": "+spec.dependencies.entries.joinToString())
                }}}
                item {Text(stringResource(R.string.market_changes),style=MaterialTheme.typography.titleMedium);Text(selected.changes)}
                item {Button(modifier=Modifier.testTag("market-install"),enabled=!pending && allowed,onClick={
                    val detailRepo=repo;val detailRevision=revision
                    pending=true;failed=false
                    scope.launch {
                        try {
                            val bytes=withContext(Dispatchers.IO) {selected.verified(download(selected))}
                            if(listing==selected && repo==selected.repo && !edit) install(selected,bytes)
                        } catch(e:CancellationException) {throw e} catch(_:Exception) {
                            failed=marketFailureForGeneration(failed,repo,revision,detailRepo,detailRevision)
                        } finally {pending=false}
                    }
                }) {Text(stringResource(label))}}
            } else {
                item {Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Text(repo,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={intent++;selectRepo(repo)},enabled=!pending && (data!=null || failed)){Text(stringResource(R.string.market_refresh))}
                }}
                summary?.current(repo,revision)?.let { value -> item {Text(stringResource(R.string.market_batch)+" · "+value)} }
                if (updates.isNotEmpty() && library!=null) item { FilledTonalButton(onClick={review=updates},enabled=!pending,modifier=Modifier.testTag("batch")) {Text(stringResource(R.string.market_batch)+" (${updates.size})")} }
                if(data?.cached==true) item {Text(stringResource(R.string.market_cached),color=MaterialTheme.colorScheme.onSurfaceVariant)}
                item { OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().testTag("market-search"),singleLine=true,placeholder={Text(stringResource(R.string.market_search))}) }
                item {Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf(null to R.string.mod_all,Category.TOOL to R.string.mod_tool,Category.FUNCTION to R.string.mod_function,Category.APPEARANCE to R.string.mod_appearance).forEach { (kind,res) ->
                        FilterChip(category==kind,{category=kind},label={Text(stringResource(res))})
                    }
                }}
                val entries=data?.listings.orEmpty().filter { item ->
                    (category==null || item.spec.category==category) && listOf(item.author,item.spec.name,item.spec.id).any { it.contains(query,true) }
                }
                if(data!=null && entries.isEmpty()) item {Text(stringResource(R.string.mod_no_match))}
                items(entries,key={it.spec.id}) { item ->
                    Card(onClick={listing=item},enabled=!pending,modifier=Modifier.fillMaxWidth().testTag("market:${item.spec.id}")) {
                        Column(Modifier.padding(16.dp)) {
                            Text(item.spec.name,style=MaterialTheme.typography.titleMedium)
                            Text("${item.author} · ${item.spec.version}",style=MaterialTheme.typography.bodySmall)
                            item.spec.description?.let {Text(it,maxLines=3)}
                        }
                    }
                }
            }
        }}
    }
}
