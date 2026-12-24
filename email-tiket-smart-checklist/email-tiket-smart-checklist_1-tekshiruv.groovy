/*
 * Tekshiruv: ScriptRunner > Script Console'ga nusxalab, Run bosing. Faqat o'qiydi, hech narsani o'zgartirmaydi.
 */
import com.atlassian.jira.component.ComponentAccessor

def ISSUE_KEY = "HELP-1"   // checklist'i qo'lda to'ldirilgan mavjud tiket
def SCHEMA_ID = 1          // Assets object schema ID raqami
def ITEMS_AQL = 'objectType = "Checklist Item" AND "Active" = true'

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
step("${ISSUE_KEY} dagi Checklists qiymati") {
    def issue = ComponentAccessor.getIssueManager().getIssueByCurrentKey(ISSUE_KEY)
    def fields = ComponentAccessor.getCustomFieldManager().getCustomFieldObjectsByName("Checklists")
    issue == null ? "tiket topilmadi" : fields.collect { issue.getCustomFieldValue(it) }.toString()
}
step("Assets bandlari") {
    def type = ComponentAccessor.getPluginAccessor().getClassLoader().findClass(
        "com.riadalabs.jira.plugins.insight.channel.external.api.facade.IQLFacade")
    def iqlFacade = ComponentAccessor.getOSGiComponentInstanceOfType(type)
    def objects
    try {
        objects = iqlFacade.findObjects(SCHEMA_ID, ITEMS_AQL)
    } catch (MissingMethodException ignored) {
        objects = iqlFacade.findObjectsByIQLAndSchema(SCHEMA_ID, ITEMS_AQL)
    }
    "${objects.size()} ta: " + objects.collect { it.getName() }.join("; ")
}
return "<pre>" + out.join("\n").replace("&", "&amp;").replace("<", "&lt;") + "</pre>"
