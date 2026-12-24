/*
 * Tekshiruv: ScriptRunner > Script Console'ga nusxalab, Run bosing. Faqat o'qiydi, hech narsani o'zgartirmaydi.
 */
import com.atlassian.jira.component.ComponentAccessor

def ISSUE_KEY = "HELP-1"   // checklist'i qo'lda to'ldirilgan mavjud tiket
def SCHEMA_KEY = "KEY"   // Assets obyekt kalitining bosh qismi
def OBJECT_TYPE = "Information System"

def out = []
def step = { String title, Closure body ->
    try {
        out << "${title}: ${body()}".toString()
    } catch (Throwable e) {
        out << "${title}: XATO ${e}".toString()
    }
}

step("Jira versiyasi") { ComponentAccessor.getComponent(com.atlassian.jira.util.BuildUtilsInfo).getVersion() }
step("Ilovalar") {
    ComponentAccessor.getPluginAccessor().getEnabledPlugins().findAll {
        def text = "${it.getKey()} ${it.getName()}".toLowerCase()
        text.contains("checklist") || text.contains("scriptrunner") || it.getKey() == "com.atlassian.servicedesk.application"
    }.collect { "${it.getName()} [${it.getKey()}] ${it.getPluginInformation()?.getVersion()}" }.join("; ")
}
step("Checklist maydonlari") {
    ComponentAccessor.getCustomFieldManager().getCustomFieldObjects().findAll {
        it.getName().toLowerCase().contains("checklist")
    }.collect { "${it.getName()} = ${it.getId()} (${it.getCustomFieldType()?.getName()})" }.join("; ") ?: "yo'q"
}
def issue = ComponentAccessor.getIssueManager().getIssueByCurrentKey(ISSUE_KEY)
def describeField = { String name ->
    ComponentAccessor.getCustomFieldManager().getCustomFieldObjectsByName(name).collect { field ->
        def value = issue.getCustomFieldValue(field)
        def items = null
        try {
            items = value?.getAt(0)?._items?.size()
        } catch (Throwable ignored) {
            // matn maydonida _items bo'lmaydi
        }
        "loyihaga ulangan: ${field.getRelevantConfig(issue) != null ? 'ha' : "yo'q"}, " +
            (value ? "to'ldirilgan" : "bo'sh") + (items == null ? "" : ", ${items} ta band")
    }.join("; ") ?: "maydon yo'q"
}
if (issue == null) {
    out << "${ISSUE_KEY}: tiket topilmadi".toString()
} else {
    step("${ISSUE_KEY}, Checklists (matn maydoni)") { describeField("Checklists") }
    step("${ISSUE_KEY}, Smart Checklist (panel ma'lumoti)") { describeField("Smart Checklist") }
}
def findItems = { String aql ->
    def type = ComponentAccessor.getPluginAccessor().getClassLoader().findClass(
        "com.riadalabs.jira.plugins.insight.channel.external.api.facade.IQLFacade")
    def iqlFacade = ComponentAccessor.getOSGiComponentInstanceOfType(type)
    def objects
    try {
        objects = iqlFacade.findObjects(aql)
    } catch (MissingMethodException ignored) {
        objects = iqlFacade.findObjectsByIQL(aql)
    }
    objects.findAll { it.getObjectKey().startsWith(SCHEMA_KEY + "-") }
}
step("Assets: faqat ${OBJECT_TYPE}") {
    def objects = findItems("objectType = \"${OBJECT_TYPE}\"".toString())
    "${objects.size()} ta, birinchi 3 tasi: " + objects.take(3).collect { it.getName().trim() }.join("; ")
}
step("Assets: ichki turlari bilan") {
    "${findItems("objectType IN objectTypeAndChildren(\"${OBJECT_TYPE}\")".toString()).size()} ta"
}
return "<pre>" + out.join("\n").replace("&", "&amp;").replace("<", "&lt;") + "</pre>"
