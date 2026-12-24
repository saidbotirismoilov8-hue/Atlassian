/*
 * Assets -> Smart Checklist, ScriptRunner for Jira Data Center uchun
 *
 * Serverga fayl qo'yilmaydi: shu matn to'liq nusxalanib, ScriptRunner'ning inline script oynasiga qo'yiladi.
 * O'rni: workflow > Create transition > Post functions > Custom script post-function,
 *        ro'yxatda BIRINCHI, "Creates the issue originally" dan OLDIN.
 * Xato bo'lsa tiket baribir ochiladi, sababi atlassian-jira.log ga yoziladi.
 */
import com.atlassian.jira.component.ComponentAccessor

// ---------- SOZLAMALAR: o'zingiznikiga almashtiring ----------
def PROJECT_KEY        = "HELP"   // pochtadan tiket ochiladigan loyiha kaliti
def CHECKLIST_FIELD    = "Checklists"  // Smart Checklist ilovasi o'zi yaratgan maydon nomi
def SCHEMA_ID          = 1        // Assets object schema ID raqami
def ITEMS_AQL          = 'objectType = "Checklist Item" AND "Active" = true'
def ATTR_SEQUENCE      = "Sequence"    // Integer: tartib raqami
def ATTR_MANDATORY     = "Mandatory"   // Boolean: majburiy band
def HEADER             = ""            // ixtiyoriy sarlavha, masalan "Tekshiruv"
def RUN_AS_USER        = ""            // ixtiyoriy: Assets'ni o'qiy oladigan xizmat hisobi (username)
def DEBUG              = false         // Test'da true: natija logga yoziladi
// --------------------------------------------------------------
def MAX_LENGTH = 32767   // Smart Checklist "Checklists" maydonining chegarasi
def TAG = "[assets-smart-checklist]"

def auth = ComponentAccessor.getJiraAuthenticationContext()
def originalUser = auth.getLoggedInUser()

try {
    if (issue.getProjectObject()?.getKey() != PROJECT_KEY) {
        return true
    }

    def fields = ComponentAccessor.getCustomFieldManager().getCustomFieldObjectsByName(CHECKLIST_FIELD)
    if (fields?.size() != 1) {
        log.error("${TAG} '${CHECKLIST_FIELD}' nomli maydon ${fields?.size() ?: 0} ta, 1 ta bo'lishi kerak".toString())
        return true
    }
    def field = fields[0]
    if (issue.getCustomFieldValue(field)?.toString()?.trim()) {
        return true   // checklist allaqachon bor, ustidan yozilmaydi
    }

    if (RUN_AS_USER) {
        def serviceUser = ComponentAccessor.getUserManager().getUserByName(RUN_AS_USER)
        if (serviceUser == null) {
            log.error("${TAG} foydalanuvchi topilmadi: ${RUN_AS_USER}".toString())
            return true
        }
        auth.setLoggedInUser(serviceUser)
    }

    def facade = { String name ->
        def type = ComponentAccessor.getPluginAccessor().getClassLoader().findClass(
            "com.riadalabs.jira.plugins.insight.channel.external.api.facade." + name)
        ComponentAccessor.getOSGiComponentInstanceOfType(type)
    }
    def iqlFacade = facade("IQLFacade")
    def objectFacade = facade("ObjectFacade")
    def attributeFacade = facade("ObjectTypeAttributeFacade")

    // Yangi versiyalarda findObjects, eskilarida findObjectsByIQLAndSchema
    def objects
    try {
        objects = iqlFacade.findObjects(SCHEMA_ID, ITEMS_AQL)
    } catch (MissingMethodException ignored) {
        objects = iqlFacade.findObjectsByIQLAndSchema(SCHEMA_ID, ITEMS_AQL)
    }

    def attributeNames = [:]
    def items = objects.collect { object ->
        def values = [:]
        objectFacade.findObjectAttributeBeans(object.getId()).each { attribute ->
            def typeId = attribute.getObjectTypeAttributeId()
            if (!attributeNames.containsKey(typeId)) {
                attributeNames[typeId] = attributeFacade.loadObjectTypeAttributeBean(typeId).getName()
            }
            def beans = attribute.getObjectAttributeValueBeans()
            values[attributeNames[typeId]] = beans ? beans[0].getValue() : null
        }
        def sequence = values[ATTR_SEQUENCE]?.toString()
        [
            // Qator uzilishi yangi band ochib yuboradi, [ ] esa status deb o'qiladi
            text     : object.getName().replaceAll(/\s+/, " ").trim().replace("[", "\\[").replace("]", "\\]"),
            sequence : sequence?.isInteger() ? sequence.toInteger() : Integer.MAX_VALUE,
            mandatory: values[ATTR_MANDATORY]?.toString() == "true"
        ]
    }.sort { a, b -> a.sequence <=> b.sequence ?: a.text <=> b.text }

    if (!items) {
        log.error("${TAG} Assets 0 ta band qaytardi (schema ${SCHEMA_ID}, AQL: ${ITEMS_AQL}, user: ${auth.getLoggedInUser()?.getName()})".toString())
        return true
    }

    def lines = items.collect { (it.mandatory ? "-! " : "- ") + it.text }
    if (HEADER) {
        lines.add(0, "# " + HEADER)
    }
    def checklist = lines.join("\n")
    if (checklist.length() > MAX_LENGTH) {
        log.error("${TAG} checklist ${checklist.length()} belgi, chegara ${MAX_LENGTH}; yozilmadi".toString())
        return true
    }

    issue.setCustomFieldValue(field, checklist)
    if (DEBUG) {
        log.warn("${TAG} ${items.size()} ta band yozildi:\n${checklist}".toString())
    }
} catch (Throwable e) {
    log.error("${TAG} checklist yozilmadi: ${e}".toString(), e)
} finally {
    if (RUN_AS_USER) {
        auth.setLoggedInUser(originalUser)
    }
}
return true
