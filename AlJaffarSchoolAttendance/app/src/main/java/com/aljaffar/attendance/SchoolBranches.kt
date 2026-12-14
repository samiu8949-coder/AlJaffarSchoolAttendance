package com.aljaffar.attendance

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class SchoolBranch(val id:String,val name:String,val databaseName:String)

/** Main Campus keeps the legacy tenant; secondary branches require explicit trusted schoolIds claims. */
internal fun resolveCloudSchoolId(claims:Map<String,Any>, branchId:String):String? {
    val base=claims["schoolId"] as? String ?: return null
    if(!base.matches(Regex("[A-Za-z0-9_-]{3,64}"))) return null
    if(branchId=="main") {
        if(claims["role"]=="teacher" && claims["schoolIds"] is List<*>) {
            val allowed=(claims["schoolIds"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
            return base.takeIf { it in allowed }
        }
        return base
    }
    if(!branchId.matches(Regex("[a-z0-9_-]{2,24}"))) return null
    val tenant=base+"-"+branchId
    if(tenant.length>64) return null
    val allowed=(claims["schoolIds"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
    return if(tenant in allowed) tenant else null
}

object SchoolBranchRegistry {
    private const val PREFS="school_branch_registry"
    private const val KEY="branches"
    private const val ACTIVE="active_branch"
    private fun prefs(context:Context)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)

    @Synchronized fun all(context:Context):List<SchoolBranch> {
        val raw=prefs(context).getString(KEY,null)
        if(raw.isNullOrBlank()) {
            val initial=listOf(SchoolBranch("main","Main Campus","aljaffar_school.db"))
            save(context,initial)
            return initial
        }
        return runCatching {
            val array=JSONArray(raw)
            buildList {
                for(i in 0 until array.length()) {
                    val item=array.getJSONObject(i)
                    val id=item.getString("id")
                    val name=item.getString("name")
                    val db=item.getString("databaseName")
                    if(id.matches(Regex("[a-z0-9_-]{2,24}")) && name.isNotBlank() &&
                        db.matches(Regex("aljaffar_(school|branch_[a-z0-9_-]+)\\.db"))) {
                        add(SchoolBranch(id,name,db))
                    }
                }
            }.ifEmpty { listOf(SchoolBranch("main","Main Campus","aljaffar_school.db")) }
        }.getOrElse { listOf(SchoolBranch("main","Main Campus","aljaffar_school.db")) }
    }

    @Synchronized private fun save(context:Context,branches:List<SchoolBranch>) {
        val array=JSONArray()
        branches.forEach { array.put(JSONObject().put("id",it.id).put("name",it.name).put("databaseName",it.databaseName)) }
        check(prefs(context).edit().putString(KEY,array.toString()).commit()) { "Could not save branch registry." }
    }

    fun activeId(context:Context):String {
        val id=prefs(context).getString(ACTIVE,"main") ?: "main"
        return all(context).firstOrNull { it.id==id }?.id ?: "main"
    }

    fun select(context:Context,id:String):SchoolBranch {
        val branch=all(context).firstOrNull { it.id==id } ?: error("Branch not found.")
        check(prefs(context).edit().putString(ACTIVE,id).commit()) { "Could not save selected branch." }
        return branch
    }

    @Synchronized fun create(context:Context,idInput:String,nameInput:String):SchoolBranch {
        val id=idInput.trim().lowercase(Locale.ROOT).replace(" ","-")
        val name=nameInput.trim()
        require(id.matches(Regex("[a-z0-9_-]{2,24}"))) { "Branch code must be 2–24 letters, digits, hyphens or underscores." }
        require(name.length in 2..80) { "Enter a branch name between 2 and 80 characters." }
        val branches=all(context)
        require(branches.none { it.id.equals(id,true) || it.name.equals(name,true) }) { "Branch code or name already exists." }
        val branch=SchoolBranch(id,name,"aljaffar_branch_$id.db")
        save(context,branches+branch)
        return branch
    }
}

@Composable
fun BranchManagementPage(
    context:Context,
    activeBranchId:String,
    onSelect:(SchoolBranch)->Unit
) {
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val branches=remember(refresh) { SchoolBranchRegistry.all(context) }
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Multi-Branch Management",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleLarge)
        Text("Har branch ka apna alag local database hai. Is se students, teachers, attendance, holidays aur reports branch-wise separate rehte hain.")
        OutlinedTextField(code,{code=it},label={Text("Branch code (e.g. north-campus)")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(name,{name=it},label={Text("Branch name")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        Button(onClick={
            runCatching { SchoolBranchRegistry.create(context,code,name) }
                .onSuccess { code="";name="";message="Branch created. Create the same branch code on each authorized device, then provision its Firebase branch claim.";requestSchoolCloudSync(context);refresh++ }
                .onFailure { message=it.message ?: "Branch could not be created." }
        },modifier=Modifier.fillMaxWidth()) { Text("Create Branch") }
        if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.primary)
        Text("Registered branches",fontWeight=FontWeight.Bold)
        LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp)) {
            items(branches,key={it.id}) { branch ->
                Card {
                    Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(branch.name,fontWeight=FontWeight.Bold)
                            Text("Code: ${branch.id}",style=MaterialTheme.typography.bodySmall)
                            if(branch.id==activeBranchId) Text("Currently selected",color=MaterialTheme.colorScheme.primary)
                        }
                        if(branch.id!=activeBranchId) TextButton(onClick={onSelect(branch)}) { Text("Switch") }
                    }
                }
            }
        }
        Text("Each branch syncs to a separate Firebase tenant. Secondary branches sync only when their exact tenant ID is included in the signed-in account schoolIds claim. Keep a separate backup for each branch.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.secondary)
    }
}
