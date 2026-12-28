/*
 * Xodimning ism-familiyasi yoki username'i orqali u qatnashgan hamma zadachalar va rollarini Excel fayl qilib yuklab olish.
 * 1000 qatorgacha bitta .xlsx yuklanadi. Undan ko'p bo'lsa, bitta .zip ichida alohida .xlsx fayllar keladi.
 * O'rnatish: ScriptRunner > REST Endpoints > Custom endpoint, ScriptRunner 9.x (Jira 10).
 * Ochish: <Jira manzili>/rest/scriptrunner/latest/custom/xodimZadachalari
 * Faqat o'qiydi: Jira'da hech narsani o'zgartirmaydi, serverga fayl yozmaydi, internetga chiqmaydi.
 */
import com.atlassian.jira.bc.issue.search.SearchService
import com.atlassian.jira.bc.user.search.UserSearchParams
import com.atlassian.jira.bc.user.search.UserSearchService
import com.atlassian.jira.component.ComponentAccessor
import com.atlassian.jira.web.bean.PagerFilter
import com.onresolve.scriptrunner.runner.rest.common.CustomEndpointDelegate
import groovy.transform.BaseScript
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.ws.rs.core.MultivaluedMap
import javax.ws.rs.core.Response

@BaseScript CustomEndpointDelegate delegate

// groups o'chirilsa, endpoint tizimga kirmaganlarga ham ochilib qoladi: olib tashlamang
xodimZadachalari(httpMethod: "GET", groups: ["jira-administrators"]) { MultivaluedMap queryParams, String body ->
    def EMPLOYEE  = queryParams.getFirst("xodim")?.toString() ?: ""
    def JQL_LIMIT = ""               // ixtiyoriy chegara, masalan: project = HELP AND created >= "2026-01-01"
    def PAGE_SIZE = 500
    def ROWS_PER_FILE = 1000         // bitta Excel fayldagi eng ko'p qator

    def html = { Object text ->
        String.valueOf(text == null ? "" : text).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")
    }
    def htmlTable = { List<String> header, List<List> rows ->
        "<table class='aui'><thead><tr>" + header.collect { "<th>${html(it)}</th>" }.join("") + "</tr></thead><tbody>" +
            rows.collect { row -> "<tr>" + row.collect { "<td>${html(it)}</td>" }.join("") + "</tr>" }.join("") + "</tbody></table>"
    }

    def page = { String content ->
        Response.ok("<!DOCTYPE html><html><head><meta charset='UTF-8'><title>Xodim zadachalari</title></head><body>${content}</body></html>".toString())
            .type("text/html;charset=UTF-8").build()
    }
    def form = "<form method='get'><label>Ism va familiya yoki username: <input name='xodim' required></label> <button>Excel yuklab olish</button></form>"

    // 1. Xodimni topish. Bir xil ismli bir necha kishi chiqsa, taxmin qilinmaydi: ro'yxat ko'rsatiladi.
    def employee = ComponentAccessor.getUserManager().getUserByName(EMPLOYEE.trim())
    if (employee == null) {
        def words = EMPLOYEE.toLowerCase().split(/\s+/).findAll { it }
        if (!words) {
            return page(form)
        }
        def params = UserSearchParams.builder().allowEmptyQuery(false).includeActive(true).includeInactive(true).build()
        def userSearch = ComponentAccessor.getComponent(UserSearchService)
        // Har bir so'z alohida qidiriladi, shuning uchun "Ism Familiya" va "Familiya Ism" bir xil ishlaydi
        def found = words.collectMany { userSearch.findUsers(it, params) }.unique { it.getKey() }.findAll { user ->
            def text = "${user.getDisplayName()} ${user.getUsername()}".toLowerCase()
            words.every { text.contains(it) }
        }
        if (!found) {
            return page("<p>${html(EMPLOYEE)}: xodim topilmadi. Aniq username'ini yozib ko'ring.</p>" + form)
        }
        if (found.size() > 1) {
            return page("<p>Bir nechta xodim topildi. Keraklisining username'ini yozing.</p>" + form +
                htmlTable(["Username", "Ism", "Email", "Faol"], found.collect {
                    [it.getUsername(), it.getDisplayName(), it.getEmailAddress(), it.isActive() ? "ha" : "yo'q"]
                }))
        }
        employee = found[0]
    }

    // 2. Har bir rol uchun JQL. Ro'yxatdagi birinchi ishlagan variant olinadi.
    def username = employee.getUsername()
    def quoted = '"' + username.replace("\\", "\\\\").replace('"', '\\"') + '"'
    def roles = [
        ["Ijrochi (assignee)", ["assignee = ${quoted}"]],
        ["Oldingi ijrochi", ["assignee WAS ${quoted}"]],
        ["Muallif (reporter)", ["reporter = ${quoted}"]],
        ["Oldingi muallif", ["reporter WAS ${quoted}"]],
        ["Yaratgan (creator)", ["creator = ${quoted}"]],
        ["Tasdiqlovchi (approver)", ["approval = approver(${quoted})", "approvals = approver(${quoted})"]],
        ["Izoh yozgan", ["issueFunction in commented(${'"by ' + quoted.substring(1)})"]],
        ["Fayl biriktirgan", ["issueFunction in fileAttached(${'"by ' + quoted.substring(1)})"]],
        ["Ish vaqtini yozgan (worklog)", ["worklogAuthor = ${quoted}"]],
        ["Statusni o'zgartirgan", ["status CHANGED BY ${quoted}"]],
        ["Ijrochini o'zgartirgan", ["assignee CHANGED BY ${quoted}"]],
        ["Kuzatuvchi (watcher)", ["watcher = ${quoted}"]],
        ["Ovoz bergan (voter)", ["voter = ${quoted}"]],
    ]
    // Foydalanuvchi tanlanadigan qo'shimcha maydonlar, shu jumladan JSM'dagi Request participants
    ComponentAccessor.getCustomFieldManager().getCustomFieldObjects().findAll {
        it.getCustomFieldType()?.getKey() =~ /(?i)userpicker|request-participants/
    }.sort { it.getName() }.each {
        roles << ["Maydon: ${it.getName()}", ["cf[${it.getIdAsLong()}] = ${quoted}"]]
    }
    roles << ["Yangilagan (yaratish, tahrir yoki izoh)", ["issuekey in updatedBy(${quoted})"]]
    // Hozirgi ijrochi "WAS" so'rovida ham chiqadi, unga "Oldingi" deb yozilmaydi
    def currentRole = ["Oldingi ijrochi": "Ijrochi (assignee)", "Oldingi muallif": "Muallif (reporter)"]

    // 3. Qidirish. JQL skriptni ishga tushirgan odamning ruxsatlari bilan ishlaydi.
    def searchService = ComponentAccessor.getComponent(SearchService)
    def runner = ComponentAccessor.getJiraAuthenticationContext().getLoggedInUser()
    def baseUrl = ComponentAccessor.getApplicationProperties().getString("jira.baseurl")
    def date = { Date value -> value ? new java.text.SimpleDateFormat("yyyy-MM-dd").format(value) : "" }
    def tasks = [:]      // issue id -> [cells, roles]
    def summary = []     // [rol, soni, JQL]
    def problems = []    // [rol, sabab]

    roles.each { role ->
        def name = role[0].toString()
        def errors = []
        def done = role[1].any { clause ->
            def jql = (JQL_LIMIT.trim() ? "(${JQL_LIMIT}) AND " : "") + clause + " ORDER BY key ASC"
            try {
                def parsed = searchService.parseQuery(runner, jql)
                if (!parsed.isValid()) {
                    errors << parsed.getErrors().getErrorMessages().join("; ")
                    return false
                }
                def messages = searchService.validateQuery(runner, parsed.getQuery())
                if (messages.hasAnyErrors()) {
                    errors << messages.getErrorMessages().join("; ")
                    return false
                }
                def found = [:]
                def start = 0
                def total = 0
                while (true) {
                    def result = searchService.search(runner, parsed.getQuery(), new PagerFilter(start, PAGE_SIZE))
                    def pageIssues = result.getResults()
                    total = result.getTotal()
                    pageIssues.each { found[it.getId()] = it }
                    start += PAGE_SIZE
                    if (!pageIssues || start >= total) {
                        break
                    }
                }
                if (found.size() < total) {
                    problems << [name, "to'liq emas: ${total} tadan ${found.size()} tasi olindi".toString()]
                }
                def count = 0
                found.each { id, issue ->
                    if (currentRole[name] && tasks[id]?.roles?.contains(currentRole[name])) {
                        return
                    }
                    if (!tasks.containsKey(id)) {
                        tasks[id] = [roles: [], cells: [
                            issue.getKey(), issue.getProjectObject()?.getName(), issue.getIssueType()?.getName(), issue.getSummary(),
                            issue.getStatus()?.getName(), date(issue.getCreated()), date(issue.getUpdated()),
                            "${baseUrl}/browse/${issue.getKey()}".toString()]]
                    }
                    tasks[id].roles << name
                    count++
                }
                summary << [name, count, jql.toString()]
                return true
            } catch (Exception e) {
                errors << e.toString()
                return false
            }
        }
        if (!done) {
            problems << [name, "tekshirilmadi: ${errors.join(' | ')}".toString()]
        }
    }

    def header = ["Kalit", "Rollari", "Loyiha", "Turi", "Sarlavha", "Status", "Yaratilgan", "Yangilangan", "Havola"]
    def rows = tasks.values().collect { [it.cells[0], it.roles.join("; ")] + it.cells.drop(1) }.sort { a, b ->
        def (projectA, numberA) = a[0].tokenize("-")
        def (projectB, numberB) = b[0].tokenize("-")
        projectA <=> projectB ?: numberA.toLong() <=> numberB.toLong()
    }
    def summaryRows = [["Xodim", "${employee.getDisplayName()} (${username})".toString(), ""], ["Jami zadacha", rows.size(), ""],
                       ["", "", ""], ["Rol", "Soni", "JQL"]] + summary
    if (problems) {
        summaryRows += [["", "", ""], ["Diqqat: to'liq tekshirilmagan rollar", "", ""]] + problems.collect { [it[0], it[1], ""] }
    }

    // 4. Excel fayl xotirada yig'iladi, qo'shimcha kutubxona kerak emas
    def xml = { Object text -> html(String.valueOf(text == null ? "" : text).replaceAll(/[^\t\n\r\x{20}-\x{D7FF}\x{E000}-\x{FFFD}\x{10000}-\x{10FFFF}]/, "")) }
    def sheet = { List<List> data, List<Integer> widths, boolean table ->
        def lastColumn = (char) (64 + widths.size())
        '<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
            (table ? '<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>' : '') +
            '<cols>' + widths.withIndex(1).collect { width, i -> "<col min=\"${i}\" max=\"${i}\" width=\"${width}\" customWidth=\"1\"/>" }.join("") + '</cols><sheetData>' +
            data.collect { row ->
                "<row>" + row.collect {
                    it instanceof Number ? "<c><v>${it}</v></c>" : "<c t=\"inlineStr\"><is><t xml:space=\"preserve\">${xml(it)}</t></is></c>"
                }.join("") + "</row>"
            }.join("") + '</sheetData>' + (table ? "<autoFilter ref=\"A1:${lastColumn}${data.size()}\"/>" : "") + '</worksheet>'
    }
    def relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    def packageNs = "http://schemas.openxmlformats.org/package/2006"
    def contentType = "application/vnd.openxmlformats-officedocument.spreadsheetml"
    def buildFile = { List<List> part, List<List> partSummary ->
        def files = [
            "[Content_Types].xml": "<Types xmlns=\"${packageNs}/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Override PartName=\"/xl/workbook.xml\" ContentType=\"${contentType}.sheet.main+xml\"/>" +
                [1, 2].collect { "<Override PartName=\"/xl/worksheets/sheet${it}.xml\" ContentType=\"${contentType}.worksheet+xml\"/>" }.join("") + "</Types>",
            "_rels/.rels": "<Relationships xmlns=\"${packageNs}/relationships\"><Relationship Id=\"rId1\" Type=\"${relationships}/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
            "xl/workbook.xml": "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"${relationships}\"><sheets>" +
                "<sheet name=\"Zadachalar\" sheetId=\"1\" r:id=\"rId1\"/><sheet name=\"Xulosa\" sheetId=\"2\" r:id=\"rId2\"/></sheets></workbook>",
            "xl/_rels/workbook.xml.rels": "<Relationships xmlns=\"${packageNs}/relationships\">" +
                [1, 2].collect { "<Relationship Id=\"rId${it}\" Type=\"${relationships}/worksheet\" Target=\"worksheets/sheet${it}.xml\"/>" }.join("") + "</Relationships>",
            "xl/worksheets/sheet1.xml": sheet([header] + part, [14, 50, 24, 18, 60, 18, 12, 12, 45], true),
            "xl/worksheets/sheet2.xml": sheet(partSummary, [42, 30, 80], false),
        ]
        def bytes = new ByteArrayOutputStream()
        def zip = new ZipOutputStream(bytes)
        files.each { path, content ->
            zip.putNextEntry(new ZipEntry(path.toString()))
            zip.write(content.toString().getBytes("UTF-8"))
            zip.closeEntry()
        }
        zip.close()
        return bytes.toByteArray()
    }

    // 5. Qatorlar ko'p bo'lsa, teng qismlarga bo'linadi: 1271 ta qator = 636 + 635
    def download = { byte[] content, String type, String fileName ->
        Response.ok(content).type(type).header("Content-Disposition", "attachment; filename=\"${fileName}\"".toString()).build()
    }
    def baseName = "xodim-${username.replaceAll(/[^A-Za-z0-9._-]/, '_')}-zadachalari"
    def fileCount = (rows.size() + ROWS_PER_FILE - 1).intdiv(ROWS_PER_FILE)
    if (fileCount <= 1) {
        return download(buildFile(rows, summaryRows), "${contentType}.sheet", "${baseName}.xlsx")
    }
    def archive = new ByteArrayOutputStream()
    def archiveZip = new ZipOutputStream(archive)
    def from = 0
    (1..fileCount).each { number ->
        def size = rows.size().intdiv(fileCount) + (number <= rows.size() % fileCount ? 1 : 0)
        def range = "${number}/${fileCount}, ${from + 1}-${from + size}-qatorlar".toString()
        archiveZip.putNextEntry(new ZipEntry("${baseName}-${number}.xlsx".toString()))
        archiveZip.write(buildFile(rows.subList(from, from + size), summaryRows.take(2) + [["Shu fayl", range, ""]] + summaryRows.drop(2)))
        archiveZip.closeEntry()
        from += size
    }
    archiveZip.close()
    return download(archive.toByteArray(), "application/zip", "${baseName}.zip")
}
