package com.quvonchbek.herolite

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*

data class HeroAccount(
    var label: String,
    val email: String,
    val password: String,
    var enabled: Boolean = true,
    var isPrimary: Boolean = false,
    var token: String = "",
    var userId: String = ""
)

data class LoginOutcome(
    val success: Boolean,
    val token: String = "",
    val userId: String = "",
    val error: String = ""
)

data class AttendanceOutcome(
    val label: String,
    val email: String,
    val statusBadge: String,
    val detail: String,
    val statusCode: Int,
    val rawBody: String
)

data class AppPrefs(
    var heroApiBase: String = "https://api.newuzbekistan.hero.study/v1",
    var defaultZoom: Float = 2.0f,
    var autoProjectorDim: Boolean = false,
    var vibrateOnScan: Boolean = true,
    var autoSubmitHeroQr: Boolean = true,
    var classRemindersEnabled: Boolean = true
)

data class ProfContact(
    val subjectId: Int,
    val subjectCode: String,
    val subjectName: String,
    val name: String,
    val email: String,
    val phone: String,
    val office: String
)

data class TranscriptSummary(
    val gpa: String,
    val ectsEarned: String,
    val ectsTotal: String,
    val departmentId: String,
    val studentIdNumber: String
)

data class StudentRequestSummary(
    val id: String,
    val serviceId: String,
    val serviceName: String,
    val status: String,
    val comment: String,
    val fileUrl: String
)

data class AcademicMilestone(
    val week: String,
    val title: String,
    val startDate: String, // yyyy-MM-dd
    val endDate: String,
    val holiday: String = ""
)

data class NewuuNewsEntry(
    val title: String,
    val url: String
)

data class CourseFormula(
    val subjectId: Int,
    var code: String,
    var name: String,
    var icon: String,
    var cwName: String,
    var cwTasksCount: Int,
    var cwTotalWeight: Double,
    var hasProject: Boolean,
    var projectWeight: Double,
    var midtermWeight: Double,
    var finalWeight: Double,
    var note: String
) {
    val cwTaskWeight: Double
        get() = if (cwTasksCount > 0) cwTotalWeight / cwTasksCount else 0.0
}

data class CourseStanding(
    val subjectId: Int,
    val code: String,
    val name: String,
    val icon: String,
    val averageCw: Double,
    val midtermMark: Double,
    val currentRating: Double,
    val gradedCount: Int,
    val absenceCount: Int,
    val availableAbsences: Int,
    val maxAllowedAbsences: Int,
    val percentAbsent: Double,
    val admitStatus: String,
    val professor: String,
    val gradedSummary: String,
    val defaultAssumedProjPct: Double = 90.0
)

data class ScheduleSession(
    val dayName: String,
    val dayIndex: Int, // Calendar.MONDAY..Calendar.SUNDAY
    val dateLabel: String,
    val timeStr: String,
    val subjectId: Int,
    val subject: String,
    val type: String,
    val room: String,
    val professor: String,
    val beginTs: Long = 0L
)

data class SubjectEventRecord(
    val lessonName: String,
    val status: Int, // 1 = Present, 2 = Late, 3 = Absent, 0 = Upcoming/Unmarked
    val dateStr: String,
    val timeStr: String,
    val mark: Double?,
    val timestamp: Long
)

data class VaultItem(
    val subjectId: Int, // 0 = General
    val subjectTag: String,
    val sourceTag: String, // "Hero Notice", "NewUU Official", "NewUU News"
    val title: String,
    val subtitle: String,
    val actionUrl: String = ""
)

class HeroAccountManager(context: Context) {

    private val prefs = context.getSharedPreferences("hero_ultra_v2_prefs", Context.MODE_PRIVATE)

    init {
        if (!prefs.contains(KEY_FORMULAS)) {
            saveFormulas(defaultFormulas())
        }
    }

    // ==================== APP SETTINGS ====================

    fun getSettings(): AppPrefs {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return AppPrefs()
        return try {
            val j = JSONObject(raw)
            AppPrefs(
                heroApiBase = j.optString("heroApiBase", "https://api.newuzbekistan.hero.study/v1"),
                defaultZoom = j.optDouble("defaultZoom", 2.0).toFloat(),
                autoProjectorDim = j.optBoolean("autoProjectorDim", false),
                vibrateOnScan = j.optBoolean("vibrateOnScan", true),
                autoSubmitHeroQr = j.optBoolean("autoSubmitHeroQr", true),
                classRemindersEnabled = j.optBoolean("classRemindersEnabled", true)
            )
        } catch (_: Exception) {
            AppPrefs()
        }
    }

    fun saveSettings(s: AppPrefs) {
        val j = JSONObject().apply {
            put("heroApiBase", s.heroApiBase.trim().trimEnd('/'))
            put("defaultZoom", s.defaultZoom.toDouble())
            put("autoProjectorDim", s.autoProjectorDim)
            put("vibrateOnScan", s.vibrateOnScan)
            put("autoSubmitHeroQr", s.autoSubmitHeroQr)
            put("classRemindersEnabled", s.classRemindersEnabled)
        }
        prefs.edit().putString(KEY_SETTINGS, j.toString()).apply()
    }

    // ==================== ACCOUNTS CONTROL ====================

    fun getAccounts(): MutableList<HeroAccount> {
        val raw = prefs.getString(KEY_ACCOUNTS, "[]") ?: "[]"
        val list = mutableListOf<HeroAccount>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val email = o.optString("email")
                val fallbackLabel = email.substringBefore("@").take(12)
                list.add(
                    HeroAccount(
                        label = o.optString("label", fallbackLabel).ifBlank { fallbackLabel },
                        email = email,
                        password = o.optString("password"),
                        enabled = o.optBoolean("enabled", true),
                        isPrimary = o.optBoolean("isPrimary", i == 0),
                        token = o.optString("token", ""),
                        userId = o.optString("userId", "")
                    )
                )
            }
        } catch (_: Exception) {
        }
        if (list.isNotEmpty() && list.none { it.isPrimary }) {
            list[0].isPrimary = true
        }
        return list
    }

    fun getPrimaryAccount(): HeroAccount? {
        val all = getAccounts()
        return all.firstOrNull { it.isPrimary } ?: all.firstOrNull()
    }

    fun getEnabledAccounts(): List<HeroAccount> {
        return getAccounts().filter { it.enabled && it.email.isNotBlank() && it.password.isNotBlank() }
    }

    fun saveAccounts(accounts: List<HeroAccount>) {
        val arr = JSONArray()
        for (acc in accounts) {
            arr.put(JSONObject().apply {
                put("label", acc.label.trim())
                put("email", acc.email.trim())
                put("password", acc.password)
                put("enabled", acc.enabled)
                put("isPrimary", acc.isPrimary)
                put("token", acc.token)
                put("userId", acc.userId)
            })
        }
        prefs.edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    fun upsertAccount(account: HeroAccount) {
        val list = getAccounts()
        val idx = list.indexOfFirst { it.email.equals(account.email.trim(), ignoreCase = true) }
        if (idx >= 0) {
            val wasPrimary = list[idx].isPrimary
            list[idx] = account.copy(isPrimary = wasPrimary)
        } else {
            // Newly added classmates are strictly for QR attendance scanning only
            list.add(account.copy(isPrimary = list.isEmpty()))
        }
        saveAccounts(list)
    }

    fun setAccountEnabled(email: String, enabled: Boolean) {
        val list = getAccounts()
        list.find { it.email.equals(email, ignoreCase = true) }?.enabled = enabled
        saveAccounts(list)
    }

    fun removeAccount(email: String) {
        // Protect owner account; only remove classmate accounts added for QR scanning
        val list = getAccounts().filterNot { !it.isPrimary && it.email.equals(email, ignoreCase = true) }
        saveAccounts(list)
    }

    fun updateToken(email: String, token: String, userId: String) {
        val list = getAccounts()
        list.find { it.email.equals(email, ignoreCase = true) }?.apply {
            this.token = token
            if (userId.isNotEmpty()) this.userId = userId
        }
        saveAccounts(list)
    }

    // ==================== HERO AUTH & ATTENDANCE ====================

    fun loginAccount(email: String, password: String): LoginOutcome {
        val apiBase = getSettings().heroApiBase
        return try {
            val url = URL("$apiBase/users/login")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
                connectTimeout = 8000
                readTimeout = 8000
            }
            val payload = JSONObject().apply {
                put("email", email.trim())
                put("pass", password)
            }
            OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it)).readText() } ?: ""
            conn.disconnect()

            if (code == 200) {
                val json = JSONObject(body)
                val token = json.optString("token", "")
                val uid = json.optString("id", "")
                if (token.isNotEmpty()) {
                    updateToken(email, token, uid)
                    LoginOutcome(true, token, uid)
                } else {
                    LoginOutcome(false, error = "Empty token returned")
                }
            } else {
                val msg = try {
                    JSONObject(body).optString("message", "HTTP $code")
                } catch (_: Exception) {
                    "HTTP $code"
                }
                LoginOutcome(false, error = msg)
            }
        } catch (e: Exception) {
            LoginOutcome(false, error = e.localizedMessage ?: "Network error")
        }
    }

    fun submitAttendance(account: HeroAccount, qrUrlStr: String): AttendanceOutcome {
        var token = account.token
        if (token.isBlank()) {
            val login = loginAccount(account.email, account.password)
            if (!login.success) {
                return AttendanceOutcome(
                    label = account.label,
                    email = account.email,
                    statusBadge = "🔴 Auth Failed",
                    detail = login.error,
                    statusCode = 401,
                    rawBody = login.error
                )
            }
            token = login.token
        }

        var res = authedGet(qrUrlStr, token)
        if (res.first == 401) {
            val relogin = loginAccount(account.email, account.password)
            if (relogin.success) {
                token = relogin.token
                res = authedGet(qrUrlStr, token)
            }
        }

        val code = res.first
        val body = res.second
        val lower = body.lowercase()

        val msgExtracted = try {
            val j = JSONObject(body)
            j.optString("message").ifBlank { j.optString("error") }.ifBlank { body }
        } catch (_: Exception) {
            body
        }.ifBlank { "HTTP $code" }

        return when {
            code in 200..299 && lower.contains("late") -> AttendanceOutcome(
                account.label, account.email, "🟡 Marked Late", msgExtracted, code, body
            )
            code in 200..299 -> AttendanceOutcome(
                account.label, account.email, "🟢 Present!", msgExtracted, code, body
            )
            lower.contains("already") -> AttendanceOutcome(
                account.label, account.email, "🟢 Already Marked", msgExtracted, code, body
            )
            lower.contains("not found") || lower.contains("expired") -> AttendanceOutcome(
                account.label, account.email, "🔴 Expired / Invalid", msgExtracted, code, body
            )
            lower.contains("late") -> AttendanceOutcome(
                account.label, account.email, "🟡 Late", msgExtracted, code, body
            )
            code == 0 -> AttendanceOutcome(
                account.label, account.email, "⚠️ Network Error", msgExtracted, 0, body
            )
            else -> AttendanceOutcome(
                account.label, account.email, "🔴 Error $code", msgExtracted, code, body
            )
        }
    }

    // ==================== COURSE FORMULAS ====================

    fun defaultFormulas(): MutableMap<Int, CourseFormula> = linkedMapOf(
        861 to CourseFormula(
            861, "CS361", "Introduction to Machine Learning", "🤖",
            "Weekly Lab Exercises", 10, 30.0, false, 0.0, 30.0, 40.0,
            "10 Lab Exercises @ 3% + 30% Midterm + 40% Final"
        ),
        882 to CourseFormula(
            882, "ECON101", "Introduction to Economics", "📈",
            "In-Class Quizzes", 5, 30.0, false, 0.0, 30.0, 40.0,
            "5 Quizzes @ 6% (Weeks 3, 5, 7, 11, 14) + 30% Midterm + 40% Final"
        ),
        885 to CourseFormula(
            885, "CS385", "Mobile Programming", "📱",
            "Practical Labs", 10, 20.0, true, 20.0, 20.0, 40.0,
            "20% Labs (10@2%) + 20% Flutter Project (Wk7) + 20% Midterm + 40% Final"
        ),
        886 to CourseFormula(
            886, "CS360", "Fundamentals of Software Engineering", "💻",
            "Coursework Assignments", 5, 30.0, false, 0.0, 30.0, 40.0,
            "5 Assignments @ 6% (W3, W4, W5, W6, W10) + 30% Midterm + 40% Final"
        )
    )

    fun getFormulas(): MutableMap<Int, CourseFormula> {
        val map = defaultFormulas()
        val raw = prefs.getString(KEY_FORMULAS, null) ?: return map
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val sid = k.toIntOrNull() ?: continue
                val f = obj.getJSONObject(k)
                map[sid] = CourseFormula(
                    subjectId = sid,
                    code = f.optString("code", map[sid]?.code ?: "CS"),
                    name = f.optString("name", map[sid]?.name ?: "Subject $sid"),
                    icon = f.optString("icon", map[sid]?.icon ?: "📘"),
                    cwName = f.optString("cwName", "Coursework"),
                    cwTasksCount = f.optInt("cwTasksCount", 10),
                    cwTotalWeight = f.optDouble("cwTotalWeight", 30.0),
                    hasProject = f.optBoolean("hasProject", false),
                    projectWeight = f.optDouble("projectWeight", 0.0),
                    midtermWeight = f.optDouble("midtermWeight", 30.0),
                    finalWeight = f.optDouble("finalWeight", 40.0),
                    note = f.optString("note", "")
                )
            }
        } catch (_: Exception) {
        }
        return map
    }

    fun saveFormulas(formulas: Map<Int, CourseFormula>) {
        val obj = JSONObject()
        for ((sid, f) in formulas) {
            obj.put(sid.toString(), JSONObject().apply {
                put("code", f.code)
                put("name", f.name)
                put("icon", f.icon)
                put("cwName", f.cwName)
                put("cwTasksCount", f.cwTasksCount)
                put("cwTotalWeight", f.cwTotalWeight)
                put("hasProject", f.hasProject)
                put("projectWeight", f.projectWeight)
                put("midtermWeight", f.midtermWeight)
                put("finalWeight", f.finalWeight)
                put("note", f.note)
            })
        }
        prefs.edit().putString(KEY_FORMULAS, obj.toString()).apply()
    }

    fun resetFormulas() {
        saveFormulas(defaultFormulas())
    }

    // ==================== LIVE SYNC & REAL FALL 2026 CACHE ====================

    fun clearPortalCache() {
        prefs.edit()
            .remove(KEY_CACHE_SCHEDULE)
            .remove(KEY_CACHE_GRADEBOOK)
            .remove(KEY_CACHE_ACTIVE_IDS)
            .remove(KEY_CACHE_NOTIFS)
            .remove(KEY_CACHE_TIME)
            .apply()
    }

    fun getCacheUpdatedTime(): String = prefs.getString(KEY_CACHE_TIME, "Seeded Fall 2026 Offline") ?: "Offline"

    fun syncPrimaryPortalData(): Boolean {
        val primary = getPrimaryAccount() ?: return false
        val apiBase = getSettings().heroApiBase

        var token = primary.token
        if (token.isBlank()) {
            val res = loginAccount(primary.email, primary.password)
            if (!res.success) return false
            token = res.token
        }

        var syncedSomething = false
        try {
            // 1. Registered active subjects only (prevents PM/Ergonomics system error leakage)
            var listRes = authedGet("$apiBase/subject/my-list", token)
            if (listRes.first == 401) {
                val relogin = loginAccount(primary.email, primary.password)
                if (relogin.success) {
                    token = relogin.token
                    listRes = authedGet("$apiBase/subject/my-list", token)
                }
            }
            if (listRes.first == 200 && listRes.second.startsWith("{")) {
                val cur = JSONObject(listRes.second).optJSONArray("currentSubject")
                if (cur != null) {
                    val ids = JSONArray()
                    for (i in 0 until cur.length()) {
                        ids.put(cur.getJSONObject(i).optString("id"))
                    }
                    prefs.edit().putString(KEY_CACHE_ACTIVE_IDS, ids.toString()).apply()
                    syncedSomething = true
                }
            }

            // 2. Full 7-day Week Schedule (Monday 00:00 -> Sunday 23:59)
            val cal = Calendar.getInstance().apply {
                firstDayOfWeek = Calendar.MONDAY
                set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
            }
            val tStart = cal.timeInMillis / 1000L
            cal.add(Calendar.DAY_OF_YEAR, 7)
            val tEnd = cal.timeInMillis / 1000L

            val schRes = authedGet("$apiBase/schedule/list?beginTime=$tStart&endTime=$tEnd", token)
            if (schRes.first == 200 && schRes.second.startsWith("[")) {
                prefs.edit().putString(KEY_CACHE_SCHEDULE, schRes.second).apply()
                syncedSomething = true
            }

            // 3. Current Semester ID & Gradebook
            val semRes = authedGet("$apiBase/gradebook/semesters-list", token)
            var semId = 181
            if (semRes.first == 200 && semRes.second.startsWith("[")) {
                val arr = JSONArray(semRes.second)
                for (i in 0 until arr.length()) {
                    val s = arr.getJSONObject(i)
                    if (s.optInt("is_open", 0) == 1) {
                        semId = s.optInt("semesters_semester_id", s.optInt("semester_id", 181))
                        break
                    }
                }
            }
            val gbRes = authedGet("$apiBase/gradebook/gradebook-data?semester_id=$semId", token)
            if (gbRes.first == 200 && gbRes.second.startsWith("{")) {
                prefs.edit().putString(KEY_CACHE_GRADEBOOK, gbRes.second).apply()
                syncedSomething = true
            }

            // 4. Announcements (latest portal announcements & Google Colab / Docs links)
            val notifRes = authedGet("$apiBase/notification/get-notification", token)
            if (notifRes.first == 200 && notifRes.second.startsWith("{")) {
                prefs.edit().putString(KEY_CACHE_NOTIFS, notifRes.second).apply()
            }

            // 5. Transcript / GPA + Official Certificate Requests
            val trRes = authedGet("$apiBase/transcript/learner", token)
            if (trRes.first == 200 && trRes.second.startsWith("{")) {
                prefs.edit().putString(KEY_CACHE_TRANSCRIPT, trRes.second).apply()
                syncedSomething = true
            }
            val reqRes = authedGet("$apiBase/learner-request/list-request", token)
            if (reqRes.first == 200 && reqRes.second.startsWith("{")) {
                prefs.edit().putString(KEY_CACHE_REQUESTS, reqRes.second).apply()
            }

            // 6. Official NewUU University News (newuu.uz/en/news)
            try {
                val nConn = (URL("https://newuu.uz/en/news").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 7000
                    readTimeout = 7000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                if (nConn.responseCode == 200) {
                    val html = BufferedReader(InputStreamReader(nConn.inputStream)).readText()
                    val linkRegex = Regex("""<a[^>]+href=["'](https://newuu\.uz/en/news/[^"']+)["'][^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
                    val newsArr = JSONArray()
                    val seen = mutableSetOf<String>()
                    for (m in linkRegex.findAll(html)) {
                        val url = m.groupValues[1]
                        val title = m.groupValues[2].replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                        if (title.length > 15 && seen.add(url)) {
                            newsArr.put(JSONObject().apply {
                                put("title", title)
                                put("url", url)
                            })
                            if (newsArr.length() >= 6) break
                        }
                    }
                    if (newsArr.length() > 0) {
                        prefs.edit().putString(KEY_CACHE_NEWUU_NEWS, newsArr.toString()).apply()
                    }
                }
                nConn.disconnect()
            } catch (_: Exception) {
            }

            if (syncedSomething) {
                val now = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date())
                prefs.edit().putString(KEY_CACHE_TIME, "Live Sync $now").apply()
            }
        } catch (_: Exception) {
        }
        return syncedSomething
    }

    // ==================== DATA ACCESSORS (LIVE CACHED + REAL FALL 2026 FALLBACK) ====================

    fun getScheduleSessions(): List<ScheduleSession> {
        val raw = prefs.getString(KEY_CACHE_SCHEDULE, null)
        if (!raw.isNullOrBlank()) {
            try {
                val parsed = mutableListOf<ScheduleSession>()
                val days = JSONArray(raw)
                val dayFmt = SimpleDateFormat("EEEE", Locale.US)
                val dateFmt = SimpleDateFormat("EEE, dd MMM", Locale.US)
                val startFmt = SimpleDateFormat("HH:mm", Locale.US)

                for (i in 0 until days.length()) {
                    val events = days.getJSONObject(i).optJSONArray("events") ?: continue
                    for (j in 0 until events.length()) {
                        val ev = events.getJSONObject(j)
                        val bSec = ev.optLong("begin_time", 0L)
                        val eSec = ev.optLong("end_time", 0L)
                        if (bSec <= 0) continue

                        val cal = Calendar.getInstance().apply { timeInMillis = bSec * 1000L }
                        val subjObj = ev.optJSONObject("subject")
                        val sid = subjObj?.optInt("id", 0) ?: ev.optInt("subject_id", 0)
                        val subjName = subjObj?.optString("name", "Class") ?: "Class"
                        val stype = ev.optJSONObject("subjectType")?.optString("name", "") ?: ""
                        val aud = ev.optJSONObject("auditorium")
                        val roomNum = aud?.optString("aud_num", "?") ?: "?"
                        val roomDesc = aud?.optString("description", "") ?: ""
                        val roomStr = if (roomDesc.isNotBlank()) "Room $roomNum ($roomDesc)" else "Room $roomNum"

                        val emp = ev.optJSONObject("employee")?.optJSONObject("person")
                        val prof = if (emp != null) {
                            "${emp.optString("first_name_en")} ${emp.optString("sur_name_en")}".replace("  ", " ").trim()
                        } else ""

                        parsed.add(
                            ScheduleSession(
                                dayName = dayFmt.format(cal.time),
                                dayIndex = cal.get(Calendar.DAY_OF_WEEK),
                                dateLabel = dateFmt.format(cal.time),
                                timeStr = "${startFmt.format(Date(bSec * 1000L))} - ${startFmt.format(Date(eSec * 1000L))}",
                                subjectId = sid,
                                subject = subjName,
                                type = stype,
                                room = roomStr,
                                professor = prof,
                                beginTs = bSec
                            )
                        )
                    }
                }
                if (parsed.isNotEmpty()) {
                    return parsed.sortedBy { it.beginTs }
                }
            } catch (_: Exception) {
            }
        }

        return emptyList()
    }

    fun getCourseStandings(): List<CourseStanding> {
        val formulas = getFormulas()
        val activeIdsRaw = prefs.getString(KEY_CACHE_ACTIVE_IDS, null)
        val activeIds = mutableSetOf<Int>()
        if (!activeIdsRaw.isNullOrBlank()) {
            try {
                val arr = JSONArray(activeIdsRaw)
                for (i in 0 until arr.length()) {
                    arr.optString(i).toIntOrNull()?.let { activeIds.add(it) }
                }
            } catch (_: Exception) {
            }
        }

        val scheduleProfBySid = getScheduleSessions()
            .filter { it.subjectId > 0 && it.professor.isNotBlank() }
            .associate { it.subjectId to it.professor }

        val gbRaw = prefs.getString(KEY_CACHE_GRADEBOOK, null)
        if (!gbRaw.isNullOrBlank()) {
            try {
                val subjects = JSONObject(gbRaw).optJSONObject("resultSubjects")
                if (subjects != null) {
                    val result = mutableListOf<CourseStanding>()
                    val keys = subjects.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val sid = k.toIntOrNull() ?: continue
                        if (activeIds.isNotEmpty() && !activeIds.contains(sid)) continue

                        val sData = subjects.getJSONObject(k)
                        val f = formulas[sid]
                        val subjObj = sData.optJSONObject("subject")
                        val name = subjObj?.optString("name", f?.name ?: "Subject $sid") ?: (f?.name ?: "Subject $sid")
                        val code = f?.code ?: subjObj?.optString("code", "SUB$sid")?.takeIf { it.isNotBlank() } ?: "SUB$sid"
                        val icon = f?.icon ?: "📘"

                        val avgArr = sData.optJSONArray("average")
                        val rkArr = sData.optJSONArray("rk")
                        val ratingArr = sData.optJSONArray("rating")
                        val avg = if (avgArr != null && avgArr.length() > 0) avgArr.getJSONObject(0).optDouble("mark", 0.0) else 0.0
                        val mid = if (rkArr != null && rkArr.length() > 0) rkArr.getJSONObject(0).optDouble("mark", 0.0) else 0.0
                        val rating = if (ratingArr != null && ratingArr.length() > 0) ratingArr.getJSONObject(0).optDouble("mark", 0.0) else 0.0

                        val events = sData.optJSONArray("events")
                        var gradedCount = 0
                        val gradedParts = mutableListOf<String>()
                        if (events != null) {
                            for (i in 0 until events.length()) {
                                val ev = events.getJSONObject(i)
                                if (!ev.isNull("mark")) {
                                    gradedCount++
                                    val ln = ev.optString("lesson_name", "").replace("Laboratory № ", "Lab ").replace("Tutorial № ", "Tut ").replace("Lecture № ", "Lec ")
                                    val mk = ev.optDouble("mark", 0.0).toInt()
                                    if (gradedParts.size < 4) gradedParts.add("$ln: $mk")
                                }
                            }
                        }

                        val admit = sData.optJSONObject("admit")
                        val absUsed = admit?.optInt("absence_count_all", 0) ?: 0
                        val avail = admit?.optInt("avaibale_count_all", 15) ?: 15
                        val pctAbs = admit?.optDouble("allPercent", 0.0) ?: 0.0
                        val admitDesc = admit?.optString("admit_description", "Permit") ?: "Permit"

                        result.add(
                            CourseStanding(
                                subjectId = sid,
                                code = code,
                                name = name,
                                icon = icon,
                                averageCw = avg,
                                midtermMark = mid,
                                currentRating = rating,
                                gradedCount = gradedCount,
                                absenceCount = absUsed,
                                availableAbsences = avail,
                                maxAllowedAbsences = absUsed + avail,
                                percentAbsent = pctAbs,
                                admitStatus = admitDesc,
                                professor = scheduleProfBySid[sid] ?: "Faculty",
                                gradedSummary = if (gradedParts.isNotEmpty()) gradedParts.joinToString(" • ") else "No graded tasks yet"
                            )
                        )
                    }
                    if (result.isNotEmpty()) {
                        return result.sortedBy { it.subjectId }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return emptyList()
    }

    fun getSubjectTimeline(subjectId: Int): List<SubjectEventRecord> {
        val gbRaw = prefs.getString(KEY_CACHE_GRADEBOOK, null) ?: return emptyList()
        val out = mutableListOf<SubjectEventRecord>()
        try {
            val subjects = JSONObject(gbRaw).optJSONObject("resultSubjects") ?: return emptyList()
            val sData = subjects.optJSONObject(subjectId.toString()) ?: return emptyList()
            val events = sData.optJSONArray("events") ?: return emptyList()
            val dateFmt = SimpleDateFormat("dd MMM, EEE", Locale.US)
            val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

            for (i in 0 until events.length()) {
                val ev = events.getJSONObject(i)
                val lname = ev.optString("lesson_name", "Session")
                val status = ev.optInt("status", 0)
                val mark: Double? = if (ev.isNull("mark")) null else ev.optDouble("mark")
                val schedArr = ev.optJSONArray("schedule")
                val schedTs = if (schedArr != null && schedArr.length() > 0) {
                    schedArr.getJSONObject(0).optLong("begin_time", 0L)
                } else 0L
                val ts = when {
                    schedTs > 0L -> schedTs
                    ev.optLong("time", 0L) > 0L -> ev.optLong("time")
                    else -> ev.optLong("updated_at", 0L)
                }
                val dateStr = if (ts > 0L) dateFmt.format(Date(ts * 1000L)) else "Scheduled"
                val timeStr = if (ts > 0L) timeFmt.format(Date(ts * 1000L)) else ""
                out.add(SubjectEventRecord(lname, status, dateStr, timeStr, mark, ts))
            }
        } catch (_: Exception) {
        }
        return out.sortedByDescending { it.timestamp }
    }

    fun getVaultItems(): List<VaultItem> {
        val list = mutableListOf(
            // NEWUU.UZ OFFICIAL RESOURCES
            VaultItem(0, "NewUU", "NewUU Official", "📅 Academic Calendar 2026–2027 PDF", "Exact Fall/Spring exam dates, holidays (Dec 8, Dec 21–Jan 1)", actionUrl = "https://newuu.uz/uploads/pages/a5e6f46499863d8c061e7cfb1ab95d23.pdf"),
            VaultItem(0, "NewUU", "NewUU Official", "📑 NewUU Exam Specification 2026 PDF", "Official examination format & grading policy document", actionUrl = "https://newuu.uz/uploads/pages/exam_spec/NewUU%20Test%20Specification_2026.pdf"),
            VaultItem(0, "NewUU", "NewUU Official", "🏛️ Academic Regulations & Policies", "Attendance 25% cap, 36h/74h rules & appeal regulations", actionUrl = "https://newuu.uz/en/menu/academic-regulations"),
            VaultItem(0, "NewUU", "NewUU Official", "📖 NewUU University Library & Services", "Digital library, advising & tutoring support (newuu.uz)", actionUrl = "https://newuu.uz/en/library"),
            VaultItem(0, "NewUU", "NewUU Official", "🔁 Retake Contracts & Student Services", "Official retake procedures & campus wellbeing support", actionUrl = "https://newuu.uz/en/student-retake-contract")
        )

        // Add live news links synced from newuu.uz/en/news
        for (news in getNewuuNews()) {
            list.add(
                VaultItem(
                    subjectId = 0,
                    subjectTag = "NewUU",
                    sourceTag = "NewUU News",
                    title = "📰 ${news.title}",
                    subtitle = "Official NewUU News • Tap to read on newuu.uz",
                    actionUrl = news.url
                )
            )
        }

        // Extract links dynamically from the signed-in student's Hero Portal announcements
        val nRaw = prefs.getString(KEY_CACHE_NOTIFS, null)
        if (!nRaw.isNullOrBlank()) {
            try {
                val all = JSONObject(nRaw).optJSONArray("all")
                if (all != null) {
                    val urlRegex = Regex("https?://[^\\s<>\"']+")
                    for (i in 0 until minOf(all.length(), 25)) {
                        val n = all.getJSONObject(i)
                        val title = n.optString("title", "").ifBlank { "Portal Announcement" }
                        val body = n.optString("body", "")
                        val foundUrl = urlRegex.find(body)?.value ?: ""
                        if (foundUrl.isNotBlank() && list.any { it.actionUrl == foundUrl }) continue
                        list.add(
                            VaultItem(
                                subjectId = 0,
                                subjectTag = "Portal",
                                sourceTag = "Hero Notice",
                                title = "📢 $title",
                                subtitle = if (foundUrl.isNotBlank()) "Extracted link from Hero announcement" else body.replace(Regex("<[^>]+>"), " ").take(100).ifBlank { "Hero portal announcement" },
                                actionUrl = foundUrl
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }
        return list
    }

    // ==================== PROFESSORS, TRANSCRIPT, REQUESTS & NEWUU CALENDAR ====================

    fun getProfessorContacts(): List<ProfContact> {
        val contacts = mutableListOf<ProfContact>()
        val seen = mutableSetOf<String>()
        for (s in getScheduleSessions()) {
            val profName = s.professor.trim()
            if (profName.isBlank()) continue
            val key = "${s.subjectId}:$profName"
            if (seen.add(key)) {
                val parts = profName.lowercase(Locale.US).split(Regex("\\s+")).filter { it.isNotBlank() }
                val guessedEmail = if (parts.size >= 2) "${parts[0].first()}.${parts.last()}@newuu.uz" else "info@newuu.uz"
                contacts.add(
                    ProfContact(
                        subjectId = s.subjectId,
                        subjectCode = s.subject.split(" ").take(2).joinToString(" "),
                        subjectName = s.subject,
                        name = profName,
                        email = guessedEmail,
                        phone = "",
                        office = s.room
                    )
                )
            }
        }
        contacts.add(
            ProfContact(0, "NewUU", "University Student Office", "NewUU Info Desk", "info@newuu.uz", "+998712024111", "Main Administration")
        )
        return contacts
    }

    fun getTranscriptSummary(): TranscriptSummary {
        val raw = prefs.getString(KEY_CACHE_TRANSCRIPT, null)
        if (!raw.isNullOrBlank()) {
            try {
                val root = JSONObject(raw)
                val t = root.optJSONObject("transcript")
                val l = root.optJSONObject("learner")
                if (t != null) {
                    return TranscriptSummary(
                        gpa = t.optString("gpa", "--"),
                        ectsEarned = t.optString("ects", "0"),
                        ectsTotal = t.optString("ects_all", "0"),
                        departmentId = l?.optString("department_id", "2") ?: "2",
                        studentIdNumber = l?.optString("id_student_univer", "") ?: ""
                    )
                }
            } catch (_: Exception) {
            }
        }
        return TranscriptSummary("--", "0", "0", "2", "")
    }

    fun getStudentRequests(): List<StudentRequestSummary> {
        val serviceNames = mapOf(
            "1" to "Certificate at place of demand",
            "2" to "Full Period Transcript",
            "3" to "Semester Transcript",
            "4" to "Proof of Study (Справка)",
            "5" to "Military Office Certificate",
            "8" to "80% English Instruction Certificate",
            "12" to "ID Card Recovery",
            "19" to "Electronic Transcript PDF",
            "27" to "Resit Exam Spring 2026"
        )
        val raw = prefs.getString(KEY_CACHE_REQUESTS, null) ?: return emptyList()
        val out = mutableListOf<StudentRequestSummary>()
        try {
            val arr = JSONObject(raw).optJSONArray("result") ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val sid = o.optString("learner_service_id", "")
                val sName = o.optJSONObject("learnerService")?.optString("name")
                    ?.takeIf { it.isNotBlank() } ?: (serviceNames[sid] ?: "Service #$sid")
                out.add(
                    StudentRequestSummary(
                        id = o.optString("id", ""),
                        serviceId = sid,
                        serviceName = sName,
                        status = o.optString("status", "1"),
                        comment = o.optString("learner_comment", ""),
                        fileUrl = o.optString("fileFullUrl", "").takeIf { it != "null" } ?: ""
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun createStudentRequest(serviceId: String, comment: String): Pair<Boolean, String> {
        val primary = getPrimaryAccount() ?: return false to "No primary account"
        val apiBase = getSettings().heroApiBase
        var token = primary.token
        if (token.isBlank()) {
            val lr = loginAccount(primary.email, primary.password)
            if (!lr.success) return false to lr.error
            token = lr.token
        }

        val deptId = getTranscriptSummary().departmentId.ifBlank { "2" }
        val boundary = "----HeroUltraBoundary${System.currentTimeMillis()}"
        fun attemptPost(tok: String): Pair<Int, String> {
            return try {
                val conn = (URL("$apiBase/learner-request/create-request").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Authorization", "Bearer $tok")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 10000
                }
                val fields = listOf(
                    "department_id" to deptId,
                    "learner_service_id" to serviceId,
                    "payment_method_id" to "",
                    "learner_comment" to comment,
                    "g_language_id[]" to "3"
                )
                val sb = StringBuilder()
                for ((k, v) in fields) {
                    sb.append("--$boundary\r\n")
                    sb.append("Content-Disposition: form-data; name=\"$k\"\r\n\r\n")
                    sb.append("$v\r\n")
                }
                sb.append("--$boundary--\r\n")
                OutputStreamWriter(conn.outputStream).use { it.write(sb.toString()) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let { BufferedReader(InputStreamReader(it)).readText() } ?: ""
                conn.disconnect()
                code to body
            } catch (e: Exception) {
                0 to (e.localizedMessage ?: "Network error")
            }
        }

        var res = attemptPost(token)
        if (res.first == 401) {
            val relogin = loginAccount(primary.email, primary.password)
            if (relogin.success) res = attemptPost(relogin.token)
        }

        if (res.first in 200..299) {
            // Refresh requests list cache
            val refreshed = authedGet("$apiBase/learner-request/list-request", token)
            if (refreshed.first == 200 && refreshed.second.startsWith("{")) {
                prefs.edit().putString(KEY_CACHE_REQUESTS, refreshed.second).apply()
            }
            return true to res.second
        }
        return false to res.second
    }

    fun getAcademicMilestones(): List<AcademicMilestone> = listOf(
        AcademicMilestone("Week 12 (Now)", "Current Week • Classes Active", "2026-11-30", "2026-12-04"),
        AcademicMilestone("Week 13", "Constitution Day Holiday (Dec 8 — No Class!)", "2026-12-08", "2026-12-08", "8-Dec Holiday"),
        AcademicMilestone("Week 14", "Last Campus Week • Econ Quiz 5", "2026-12-14", "2026-12-18"),
        AcademicMilestone("Winter Break", "Two-Week Winter Holiday", "2026-12-21", "2027-01-01", "Holiday"),
        AcademicMilestone("Week 15", "Online Revision Week (Finals Prep)", "2027-01-04", "2027-01-08"),
        AcademicMilestone("Week 16 — EXAMS", "FALL SEMESTER FINAL EXAMS", "2027-01-11", "2027-01-15"),
        AcademicMilestone("Post-Semester", "Grading & Paper Review / Appeals (Remote)", "2027-01-18", "2027-01-22"),
        AcademicMilestone("Post-Semester", "Resit Registration & Resit Exams", "2027-01-25", "2027-02-05")
    )

    fun getNewuuNews(): List<NewuuNewsEntry> {
        val raw = prefs.getString(KEY_CACHE_NEWUU_NEWS, null)
        val out = mutableListOf<NewuuNewsEntry>()
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(NewuuNewsEntry(o.optString("title"), o.optString("url")))
                }
            } catch (_: Exception) {
            }
        }
        if (out.isEmpty()) {
            out.add(NewuuNewsEntry("21 Nov 2026: NewUU Researcher in International Antiviral Study", "https://newuu.uz/en/news/researcher-from-the-new-uzbekistan-university-participates-in-an-international-study-aimed-at-identifying-a-promising-antiviral-compound-against-the-monkeypox-virus"))
            out.add(NewuuNewsEntry("NewUU Academic Calendar 2026–2027 (Official Portal)", "https://newuu.uz/en/academic-calendar"))
        }
        return out
    }

    private fun authedGet(urlStr: String, token: String): Pair<Int, String> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
                connectTimeout = 10000
                readTimeout = 10000
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it)).readText() } ?: ""
            conn.disconnect()
            code to body
        } catch (e: Exception) {
            0 to (e.localizedMessage ?: "Timeout")
        }
    }

    companion object {
        private const val KEY_ACCOUNTS = "accounts_v2_json"
        private const val KEY_SETTINGS = "app_settings_json"
        private const val KEY_FORMULAS = "course_formulas_json"
        private const val KEY_CACHE_SCHEDULE = "cache_schedule_json"
        private const val KEY_CACHE_GRADEBOOK = "cache_gradebook_json"
        private const val KEY_CACHE_ACTIVE_IDS = "cache_active_ids_json"
        private const val KEY_CACHE_NOTIFS = "cache_notifs_json"
        private const val KEY_CACHE_TRANSCRIPT = "cache_transcript_json"
        private const val KEY_CACHE_REQUESTS = "cache_requests_json"
        private const val KEY_CACHE_NEWUU_NEWS = "cache_newuu_news_json"
        private const val KEY_CACHE_TIME = "cache_sync_time"
    }
}
