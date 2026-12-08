package app.filmmerkezi.tv.updates

import org.json.JSONObject

internal enum class PolicyState { NONE, CACHED, CHECKING, CURRENT, UPDATED, FAILED, CANCELLED }
internal data class PolicyRepository(val key:String,val enabled:Boolean,val revision:Long,val rules:Int)
internal data class NetworkPolicyStatus(val state:PolicyState,val revisions:String="",val ruleCount:Int=0,val canCheck:Boolean=false,val error:String="") {
    companion object {
        fun project(repositories:List<JSONObject>,checks:Map<String,RepositoryCheck>):NetworkPolicyStatus {
            return fromFacts(facts(repositories),checks)
        }
        fun facts(repositories:List<JSONObject>)=repositories.filter{it.has("networkPolicy")}.map{repo->
            val policy=repo.getJSONObject("networkPolicy")
            PolicyRepository(repo.getString("key"),repo.optBoolean("enabled",true),policy.getLong("revision"),JSONObject(policy.getString("raw")).getJSONArray("rules").length())
        }
        fun fromFacts(cached:List<PolicyRepository>,checks:Map<String,RepositoryCheck>):NetworkPolicyStatus {
            val enabled=cached.filter{it.enabled}
            val states=enabled.mapNotNull{checks[it.key]}
            val errors=states.filter{it.state==CheckState.FAILED}.map{it.error}.filter(String::isNotBlank)
            val state=when{
                cached.isEmpty()->PolicyState.NONE
                states.any{it.state==CheckState.CHECKING}->PolicyState.CHECKING
                errors.isNotEmpty()||states.any{it.state==CheckState.FAILED}->PolicyState.FAILED
                states.any{it.state==CheckState.CANCELLED}->PolicyState.CANCELLED
                enabled.isNotEmpty()&&states.size==enabled.size&&states.all{it.state==CheckState.CURRENT}->
                    if(states.any{it.policyUpdated})PolicyState.UPDATED else PolicyState.CURRENT
                else->PolicyState.CACHED
            }
            return NetworkPolicyStatus(state,cached.map{it.revision}.distinct().sorted().joinToString(", "),
                cached.sumOf{it.rules},enabled.isNotEmpty(),errors.joinToString("\n"))
        }
    }
}
