"""Regenerate the actual update state bodies in a private test-only directory."""
from pathlib import Path
import shutil,sys
root=Path(sys.argv[1]);out=Path(sys.argv[2])
app=root/'app/src/main/java/me/rerere/rikkahub'
source=(app/'utils/UpdateChecker.kt').read_text().splitlines()
def unique(predicate):
    matches=[i for i,line in enumerate(source) if predicate(line)]
    if len(matches)!=1: raise ValueError("Expected one update source boundary")
    return matches[0]
start=unique(lambda l:l.startswith("    fun downloadUpdate("))
close=next(i for i in range(start+1,len(source)) if source[i]=="}")
model=unique(lambda l:l=="data class UpdateInfo(")
end=next(i for i in range(model+1,len(source)) if source[i]==")")
lines=[l for l in source[:start]+source[close:end+1] if not l.startswith(("import android.","import androidx.core.net.toUri"))]
(out/"UpdateCheckerSlice.kt").write_text("\n".join(lines)+"\n")
for path in [app/'utils/UiState.kt',root/'mod/host/src/main/java/me/rerere/mod/UpdateChannel.kt',root/'mod/host/src/main/java/me/rerere/mod/UpdateSources.kt']:
    shutil.copyfile(path,out/path.name)
for owner,rel in [('Chat','chat/ChatVM.kt'),('Profile','home/ProfileVM.kt')]:
    src=(app/'ui/pages'/rel).read_text()
    if src.count('    val updateState')!=1: raise ValueError("Expected one actual VM updateState property")
    start=src.index('    val updateState')
    end=src.index('\n\n',start)
    prop=src[start:end]
    (out/(owner+"VMUpdateStateSlice.kt")).write_text(
        "package me.rerere.rikkahub.utils\nimport kotlinx.coroutines.CoroutineScope\nimport kotlinx.coroutines.flow.*\nimport me.rerere.rikkahub.data.datastore.Settings\n"+
        "class "+owner+"VMUpdateStateSlice(updateChecker:UpdateChecker, private val settingsStore:EntrySettingsStore, viewModelScope:CoroutineScope) {\n"+prop+"\n}\n")
