@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package me.rerere.mod

import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*

val PluginIcon by lazy {
    ImageVector.Builder("Plugin",24.dp,24.dp,24f,24f).apply {
        group(rotate=45f,pivotX=12f,pivotY=12f,translationX=0.9f,translationY=-0.5f) {
            path(stroke=SolidColor(Color.Black),strokeLineWidth=1.6f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round) {
                moveTo(9f,1.5f);lineTo(9f,6.5f);moveTo(15f,1.5f);lineTo(15f,6.5f)
                moveTo(5f,6.5f);lineTo(19f,6.5f);moveTo(6f,6.5f);lineTo(6f,10.5f)
                curveTo(6f,14f,8.3f,16.5f,12f,16.5f);curveTo(15.7f,16.5f,18f,14f,18f,10.5f);lineTo(18f,6.5f)
                moveTo(12f,16.5f);lineTo(12f,19f);curveTo(12f,21.21f,10.21f,22.5f,8f,22.5f);lineTo(7.8f,22.5f)
            }
        }
    }.build()
}

object PluginBootstrap {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    fun restore(context:Context) {
        val app=context.applicationContext
        scope.launch {
            if (java.io.File(app.filesDir,"plugins/index.json").isFile) {
                try { Libraries.get(app).load() } catch (_:Exception) { android.util.Log.w("Plugins","Startup skipped") }
            }
        }
    }
}

private data class PermissionScreen(val row:PluginRow?,val edit:PermissionEdit)

private data class Candidate(val bytes:ByteArray,val origin:String?,val spec:PluginManifest,val updating:String?,val catalog:Boolean,val converted:Boolean)

@Composable
fun PluginPage(back:()->Unit) {
    val context=LocalContext.current
    var failed by remember { mutableStateOf(false) }
    val lib by produceState<PluginLibrary?>(null,context) {
        value=withContext(Dispatchers.IO) { runCatching { Libraries.get(context).also { it.load() } }.getOrNull() }
        failed = value == null
    }
    val library=lib
    if (library==null) {
        Column(Modifier.systemBarsPadding().padding(20.dp)) {
            PluginBack(back)
            if (failed) Text(stringResource(R.string.mod_unsafe)) else CircularProgressIndicator()
        }
    } else PluginManager(library,back)
}

@Composable
internal fun PluginBack(back:()->Unit) {
    FilledTonalIconButton(onClick=back,shapes=IconButtonDefaults.shapes(),
        colors=IconButtonDefaults.filledTonalIconButtonColors(containerColor=MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Icon(HugeIcons.ArrowLeft01,contentDescription=stringResource(R.string.mod_back))
    }
}

@Composable
private fun Option(text:String,enabled:Boolean=true,destructive:Boolean=false,modifier:Modifier=Modifier,action:()->Unit) {
    val foreground=if(destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(modifier.fillMaxWidth().clickable(enabled=enabled,onClick=action).padding(horizontal=16.dp,vertical=17.dp)) {
        Text(text,color=if(enabled) foreground else foreground.copy(alpha=0.38f),style=MaterialTheme.typography.bodyLarge)
    }
}

/** Keep all three original installation actions reachable at short heights. */
@Composable
internal fun PluginInstallChoices(onMarket:()->Unit,onLocal:()->Unit,onGithub:()->Unit) {
    Column(Modifier.fillMaxWidth().testTag("plugin-install-choices").verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.mod_install),Modifier.padding(horizontal=20.dp),style=MaterialTheme.typography.titleLarge)
        Option(stringResource(R.string.market_title),modifier=Modifier.testTag("market-open"),action=onMarket)
        Option(stringResource(R.string.mod_zip),modifier=Modifier.testTag("plugin-install-local"),action=onLocal)
        Option(stringResource(R.string.mod_github),modifier=Modifier.testTag("plugin-install-github"),action=onGithub)
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
internal fun PluginManager(lib:PluginLibrary,back:()->Unit) {
    val context=LocalContext.current
    val state by lib.state.collectAsState()
    var selected by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<Category?>(null) }
    var market by remember { mutableStateOf<String?>(null) }
    var modal by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Candidate?>(null) }
    var permissionScreen by remember { mutableStateOf<PermissionScreen?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    val snack=remember { SnackbarHostState() }
    val row=state.rows.firstOrNull { it.spec.id==selected }
    fun perform(operation: suspend ()->Unit) {
        if (busy) return
        busy=true
        scope.launch {
            try { operation() }
            catch (e:CancellationException) { throw e }
            catch (_:PermissionEditConflict) { scope.launch { snack.showSnackbar(context.getString(R.string.mod_policy_stale)) } }
            catch (_:CompatiblePackage.Unsupported) { scope.launch { snack.showSnackbar(context.getString(R.string.mod_compat_unsupported)) } }
            catch (_:Exception) { scope.launch { snack.showSnackbar(context.getString(R.string.mod_invalid)) } }
            finally { busy=false }
        }
    }
    fun modify(action:()->Unit) = perform { withContext(Dispatchers.IO) { action() } }
    fun inspect(origin:String?,expected:String?,catalog:Boolean=false,localZip:Boolean=false,read:()->ByteArray) = perform {
        val candidate=withContext(Dispatchers.IO) {
            val original=read()
            val (bytes,spec)=try { original to PluginPackage.read(original).spec } catch (e:Exception) {
                if(!localZip || origin!=null || catalog || expected!=null) throw e
                // Only known local third-party formats get the compatibility warning.
                // Preserve the original native error when no foreign format was recognized.
                val converted=try { CompatiblePackage.convert(original) }
                    catch (_:CompatiblePackage.Unrecognized) { throw e }
                converted to PluginPackage.read(converted).spec
            }
            require(expected==null || spec.id==expected)
            val current=state.rows.find { it.spec.id==spec.id }
            val repo=origin?.let { GitHubSource.normalize(it).substringBefore("/releases/") }
            if (current!=null) {
                require(!current.version.pinned && current.version.origin==repo && (!current.version.catalog || catalog))
                if (current.version.hash==bytes.digest()) return@withContext null
                require(!PluginManifest.meets(current.spec.version,spec.version))
            }
            Candidate(bytes,repo,spec,current?.spec?.id,catalog,bytes!==original)
        }
        if (candidate==null) snack.showSnackbar(context.getString(R.string.mod_ready)) else pending=candidate
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) inspect(null,null,localZip=true) { requireNotNull(context.contentResolver.openInputStream(uri)).use { it.bounded(PluginPackage.MAX) } }
    }
    permissionScreen?.let { screen ->
        PermissionPage(screen.row,screen.edit.rule,{permissionScreen=null}) { rule ->
            modify { lib.savePermissionEdit(screen.edit,rule) }
        }
        return
    }
    if(market!=null) {
        MarketPage(state,checkNotNull(market),{market=null}, library=lib) { listing,bytes ->
            market=null
            inspect(listing.repo,listing.spec.id,true){listing.verified(bytes)}
        }
        return
    }
    BackHandler(enabled=row!=null) { selected=null }
    val scroll=TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val installLabel=stringResource(R.string.mod_install)
    Scaffold(modifier=Modifier.nestedScroll(scroll.nestedScrollConnection),topBar={
        LargeFlexibleTopAppBar(title={Text(row?.spec?.name ?: stringResource(R.string.mod_plugins),maxLines=1,overflow=TextOverflow.Ellipsis)},
            navigationIcon={PluginBack { if(row==null) back() else selected=null }},
            scrollBehavior=scroll,
            actions={TextButton(onClick={
                val target=row
                if(selected!=null && target==null) scope.launch { snack.showSnackbar(context.getString(R.string.mod_policy_stale)) }
                else try { permissionScreen=PermissionScreen(target,lib.beginPermissionEdit(target?.subject)) }
                catch (_:PermissionEditConflict) { scope.launch { snack.showSnackbar(context.getString(R.string.mod_policy_stale)) } }
                catch (_:Exception) { scope.launch { snack.showSnackbar(context.getString(R.string.mod_invalid)) } }
            },enabled=!busy,modifier=Modifier.testTag("permissions")) { Text(stringResource(R.string.mod_permissions)) }})
    },
        snackbarHost={ SnackbarHost(snack) }) { pad ->
        key(selected) { LazyColumn(Modifier.padding(pad).fillMaxSize().testTag("plugins"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (state.error) item {
                Column {
                    Text(stringResource(R.string.mod_unsafe),color=MaterialTheme.colorScheme.error)
                    if(!lib.runtime.permissions.isHealthy()) TextButton(enabled=!busy,onClick={modal="repair-policy"}) {
                        Text(stringResource(R.string.mod_policy_recover))
                    }
                }
            }
            if (row==null) {
                item {
                    val masterLabel=stringResource(R.string.mod_master)
                    ListItem(headlineContent={ Text(masterLabel) },trailingContent={
                        Switch(!state.paused,{ enabled -> modify { if(enabled) Recovery.resume(context,lib) else lib.pause(true) } },
                            Modifier.testTag("master").semantics { contentDescription=masterLabel },enabled=!busy)
                    })
                }
                if (state.rows.isNotEmpty()) {
                item { FilledTonalButton(onClick={modal="install"},enabled=!busy,modifier=Modifier.testTag("install")) {Text(installLabel)} }
                item { OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().testTag("filter"),singleLine=true,placeholder={Text(stringResource(R.string.mod_search))}) }
                item { Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    for ((type,label) in listOf(null to R.string.mod_all,Category.TOOL to R.string.mod_tool,Category.FUNCTION to R.string.mod_function,Category.APPEARANCE to R.string.mod_appearance)) {
                        FilterChip(category==type,{category=type},label={ Text(stringResource(label)) })
                    }
                } }
                }
                val shown=state.rows.filter { (category==null || category==it.spec.category) && (it.spec.name.contains(query,true) || it.spec.id.contains(query,true)) }
                if(shown.isEmpty()) item {
                    Column(Modifier.fillMaxWidth().padding(vertical=36.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(16.dp)) {
                        Surface(shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.surfaceContainerHighest) {
                            Icon(PluginIcon,null,Modifier.padding(22.dp).size(44.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(stringResource(if(state.rows.isEmpty()) R.string.mod_empty else R.string.mod_no_match),color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(state.rows.isEmpty()) FilledTonalButton(onClick={modal="install"},enabled=!busy,modifier=Modifier.testTag("install")) { Text(installLabel) }
                    }
                }
                items(shown,key={it.spec.id}) { entry ->
                    val id=entry.spec.id
                    Card(onClick={selected=id},modifier=Modifier.fillMaxWidth().testTag("row:$id")) {
                        Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.spec.name,style=MaterialTheme.typography.titleMedium)
                                Text("$id · ${entry.spec.version}",style=MaterialTheme.typography.bodySmall)
                                entry.version.fault?.let { Text(stringResource(R.string.mod_suspended)+" · "+it.name,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error) }
                            }
                            Switch(entry.version.enabled && !state.paused,{ on -> modify { lib.toggle(id,on) } },
                                Modifier.testTag("toggle:$id").semantics { contentDescription=entry.spec.name },enabled=!busy && !state.paused)
                        }
                    }
                }
            } else {
                val spec=row.spec;val v=row.version;val id=spec.id
                item { Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text(spec.name,Modifier.testTag("plugin-detail-name"),style=MaterialTheme.typography.titleMedium)
                        Text("$id · ${spec.version}",style=MaterialTheme.typography.bodyMedium)
                        spec.description?.let { Text(it) }
                        Text(stringResource(R.string.mod_origin)+": "+(v.origin ?: stringResource(R.string.mod_local)))
                        if(spec.dependencies.isNotEmpty()) Text(stringResource(R.string.mod_requires)+": "+spec.dependencies.keys.joinToString())
                        var expanded by remember(v.hash) { mutableStateOf(false) }
                        TextButton(onClick={expanded=!expanded},modifier=Modifier.testTag("digest")) { Text("SHA-256") }
                        if(expanded) Text(v.hash,style=MaterialTheme.typography.bodySmall)
                    }
                } }
                item { Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        val pinnedLabel=stringResource(R.string.mod_pinned)
                        Text(pinnedLabel,Modifier.weight(1f))
                        Switch(v.pinned,{on -> modify {lib.pin(id,on)}},Modifier.semantics { contentDescription=pinnedLabel },enabled=!busy)
                    }
                    if(v.origin!=null) Option(stringResource(R.string.mod_update),!busy && !v.pinned) { inspect(v.origin,id,v.catalog){
                            if(v.catalog) Marketplace(java.io.File(context.filesDir,"mod-market")).update(row).download()
                            else GitHubSource.download(v.origin)
                        } }
                    if(v.previous!=null) Option(stringResource(R.string.mod_rollback),!busy) {modal="rollback"}
                    if(state.rows.size>1) {
                        Option(stringResource(R.string.mod_up),!busy && row!=state.rows.first()){modify{lib.move(id,-1)}}
                        Option(stringResource(R.string.mod_down),!busy && row!=state.rows.last()){modify{lib.move(id,1)}}
                    }
                    Option(stringResource(R.string.mod_remove),!busy,true,Modifier.testTag("remove")){modal="remove"}
                } }
            }
        } }
    }
    if (modal=="install") ModalBottomSheet(onDismissRequest={modal=""}) {
        PluginInstallChoices(
            onMarket={modal="";market=Marketplace.DEFAULT},
            onLocal={modal="";picker.launch(arrayOf("application/zip","application/octet-stream","application/x-zip-compressed"))},
            onGithub={modal="github"},
        )
    }
    val candidate=pending
    if (candidate != null) me.rerere.ui.components.RikkaConfirmDialog(
        show = true,
        title = stringResource(R.string.mod_review),
        confirmText = stringResource(R.string.mod_install),
        dismissText = stringResource(R.string.mod_cancel),
        onConfirm = { pending=null; modify { lib.install(candidate.bytes,candidate.origin,candidate.updating,candidate.catalog) } },
        onDismiss = { pending=null },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            val spec=candidate.spec
            Text("${spec.name} · ${spec.version}",style=MaterialTheme.typography.titleMedium)
            Text(spec.id + " · " + (candidate.origin ?: stringResource(R.string.mod_local)),color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(candidate.converted) Text(stringResource(R.string.mod_compat_preview))
            Text(Access.entries.filter { it.key in spec.permissions }.map { permissionName(it) }.joinToString())
            val old=state.rows.firstOrNull { it.spec.id==spec.id }
            if (old!=null) {
                val added=spec.permissions-old.spec.permissions.toSet()
                if (added.isNotEmpty()) Text(stringResource(R.string.mod_changes)+": "+Access.entries.filter {it.key in added}.map {permissionName(it)}.joinToString(),color=MaterialTheme.colorScheme.error)
            }
            Text(stringResource(R.string.mod_notice))
            var expanded by remember(candidate) { mutableStateOf(false) }
            TextButton(onClick={expanded=!expanded}) { Text("SHA-256") }
            if (expanded) Text(candidate.bytes.digest(),style=MaterialTheme.typography.bodySmall)
        }
    }
    if(modal=="repair-policy") PolicyRecoveryConfirmation(
        confirm={modal="";modify { lib.recoverPermissions() }},
        dismiss={modal=""}
    )
    if (modal in listOf("remove","rollback","github")) me.rerere.ui.components.RikkaConfirmDialog(
        show = true,
        title = stringResource(when(modal){"github"->R.string.mod_github;"rollback"->R.string.mod_rollback;else->R.string.mod_remove}),
        confirmText = stringResource(R.string.mod_confirm),
        dismissText = stringResource(R.string.mod_cancel),
        onDismiss = { modal="" },
        onConfirm = {
            when(modal){
                "github" -> { val src=address;inspect(src,null){GitHubSource.download(src)} }
                "remove" -> row?.let { selected=null;modify {lib.remove(it.spec.id)} }
                "rollback" -> row?.let { modify {lib.rollback(it.spec.id)} }
            };modal=""
        },
    ) {
        if(modal=="github") OutlinedTextField(address,{address=it},Modifier.fillMaxWidth(),placeholder={Text("owner/repo")},singleLine=true)
        else Text(stringResource(if(modal=="remove") R.string.mod_remove_msg else R.string.mod_rollback_msg))
    }
}

@Composable
private fun PermissionPage(row:PluginRow?,initial:Rule,close:()->Unit,save:(Rule)->Unit) {
    val key=row?.subject?.key
    var rule by remember { mutableStateOf(initial) }
    val names=mapOf(Choice.INHERIT to R.string.mod_inherit,Choice.ASK to R.string.mod_ask,Choice.ALLOW to R.string.mod_allow,Choice.DENY to R.string.mod_deny)
    BackHandler(onBack=close)
    val scroll=TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(modifier=Modifier.nestedScroll(scroll.nestedScrollConnection),topBar={
        LargeFlexibleTopAppBar(title={ Text(stringResource(R.string.mod_permissions)) },navigationIcon={PluginBack(close)},scrollBehavior=scroll,
            actions={TextButton(onClick={
                save(rule);close()
            }) {Text(stringResource(R.string.mod_apply))}})
    }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp)) {
            row?.let { Text(it.spec.name,style=MaterialTheme.typography.titleMedium) }
            val modes=if(row==null) Mode.entries.toList() else listOf(null)+Mode.entries
            Column(Modifier.selectableGroup()) {
                modes.forEach { mode ->
                    Row(Modifier.fillMaxWidth().selectable(selected=rule.mode==mode,role=Role.RadioButton,onClick={rule=rule.copy(mode=mode)})
                        .padding(vertical=12.dp,horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                        RadioButton(rule.mode==mode,onClick=null)
                        Text(stringResource(when(mode){null->R.string.mod_inherit;Mode.DEVELOPER->R.string.mod_developer;Mode.STANDARD->R.string.mod_standard}))
                    }
                }
            }
            for (access in Access.entries.filter { row==null || it.key in row.spec.permissions }) {
                val choice=rule.choices[access.key] ?: Choice.INHERIT
                var show by remember(access) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(permissionName(access),Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                    Box {
                        TextButton(onClick={show=true}) { Text(stringResource(names.getValue(choice))) }
                        DropdownMenu(expanded=show,onDismissRequest={show=false}) {
                            names.forEach { (c,label) -> DropdownMenuItem(text={Text(stringResource(label))},onClick={
                                rule=rule.copy(choices=rule.choices+(access.key to c));show=false
                            }) }
                        }
                    }
                }
            }
            TextButton(onClick={rule=Rule(if(key==null) Mode.STANDARD else null)}) { Text(stringResource(R.string.mod_reset)) }
        }
    }
}
