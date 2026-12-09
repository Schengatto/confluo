package it.farnararo.confluo.model

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

data class CountryDialCode(
    val iso: String,
    val name: String,
    val dialCode: String,
) {
    val flag: String
        get() {
            val upper = iso.uppercase(Locale.US)
            if (upper.length != 2) return "🌐"
            val first = Character.codePointAt(upper, 0) - 'A'.code + 0x1F1E6
            val second = Character.codePointAt(upper, 1) - 'A'.code + 0x1F1E6
            return String(Character.toChars(first)) + String(Character.toChars(second))
        }
}

object PhoneCountryCodes {

    val all: List<CountryDialCode> = listOf(
        CountryDialCode("IT", "Italia / Italy", "+39"),
        CountryDialCode("US", "Stati Uniti / United States", "+1"),
        CountryDialCode("GB", "Regno Unito / United Kingdom", "+44"),
        CountryDialCode("FR", "Francia / France", "+33"),
        CountryDialCode("DE", "Germania / Germany", "+49"),
        CountryDialCode("ES", "Spagna / Spain", "+34"),
        CountryDialCode("CH", "Svizzera / Switzerland", "+41"),
        CountryDialCode("AT", "Austria", "+43"),
        CountryDialCode("BE", "Belgio / Belgium", "+32"),
        CountryDialCode("NL", "Paesi Bassi / Netherlands", "+31"),
        CountryDialCode("PT", "Portogallo / Portugal", "+351"),
        CountryDialCode("IE", "Irlanda / Ireland", "+353"),
        CountryDialCode("LU", "Lussemburgo / Luxembourg", "+352"),
        CountryDialCode("PL", "Polonia / Poland", "+48"),
        CountryDialCode("RO", "Romania", "+40"),
        CountryDialCode("GR", "Grecia / Greece", "+30"),
        CountryDialCode("SE", "Svezia / Sweden", "+46"),
        CountryDialCode("NO", "Norvegia / Norway", "+47"),
        CountryDialCode("DK", "Danimarca / Denmark", "+45"),
        CountryDialCode("FI", "Finlandia / Finland", "+358"),
        CountryDialCode("CZ", "Repubblica Ceca / Czechia", "+420"),
        CountryDialCode("HU", "Ungheria / Hungary", "+36"),
        CountryDialCode("HR", "Croazia / Croatia", "+385"),
        CountryDialCode("SI", "Slovenia", "+386"),
        CountryDialCode("BG", "Bulgaria", "+359"),
        CountryDialCode("SK", "Slovacchia / Slovakia", "+421"),
        CountryDialCode("RS", "Serbia", "+381"),
        CountryDialCode("UA", "Ucraina / Ukraine", "+380"),
        CountryDialCode("RU", "Russia", "+7"),
        CountryDialCode("TR", "Turchia / Turkey", "+90"),
        CountryDialCode("CA", "Canada", "+1"),
        CountryDialCode("MX", "Messico / Mexico", "+52"),
        CountryDialCode("BR", "Brasile / Brazil", "+55"),
        CountryDialCode("AR", "Argentina", "+54"),
        CountryDialCode("CL", "Cile / Chile", "+56"),
        CountryDialCode("CO", "Colombia", "+57"),
        CountryDialCode("PE", "Perù / Peru", "+51"),
        CountryDialCode("AU", "Australia", "+61"),
        CountryDialCode("NZ", "Nuova Zelanda / New Zealand", "+64"),
        CountryDialCode("JP", "Giappone / Japan", "+81"),
        CountryDialCode("KR", "Corea del Sud / South Korea", "+82"),
        CountryDialCode("CN", "Cina / China", "+86"),
        CountryDialCode("TW", "Taiwan", "+886"),
        CountryDialCode("HK", "Hong Kong", "+852"),
        CountryDialCode("SG", "Singapore", "+65"),
        CountryDialCode("IN", "India", "+91"),
        CountryDialCode("ID", "Indonesia", "+62"),
        CountryDialCode("MY", "Malaysia", "+60"),
        CountryDialCode("PH", "Filippine / Philippines", "+63"),
        CountryDialCode("TH", "Thailandia / Thailand", "+66"),
        CountryDialCode("VN", "Vietnam", "+84"),
        CountryDialCode("AE", "Emirati Arabi Uniti / UAE", "+971"),
        CountryDialCode("SA", "Arabia Saudita / Saudi Arabia", "+966"),
        CountryDialCode("IL", "Israele / Israel", "+972"),
        CountryDialCode("EG", "Egitto / Egypt", "+20"),
        CountryDialCode("MA", "Marocco / Morocco", "+212"),
        CountryDialCode("TN", "Tunisia", "+216"),
        CountryDialCode("ZA", "Sudafrica / South Africa", "+27"),
        CountryDialCode("NG", "Nigeria", "+234"),
        CountryDialCode("KE", "Kenya", "+254"),
    )

    private val byIso: Map<String, CountryDialCode> = all.associateBy { it.iso.uppercase(Locale.US) }

    fun countryForIso(iso: String?): CountryDialCode? {
        val clean = iso?.trim()?.uppercase(Locale.US).orEmpty()
        if (clean.length != 2) return null
        return byIso[clean]
    }

    fun inferDefaultCountry(context: Context): CountryDialCode {
        val tm = runCatching {
            context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        }.getOrNull()

        val candidates = listOfNotNull(
            runCatching { tm?.simCountryIso }.getOrNull(),
            runCatching { tm?.networkCountryIso }.getOrNull(),
            Locale.getDefault().country,
        )
        for (iso in candidates) {
            countryForIso(iso)?.let { return it }
        }
        return byIso["IT"] ?: all.first()
    }

    fun isVerificationCodePrompt(botMessage: String): Boolean {
        val lower = botMessage.lowercase(Locale.US)
        if (lower.isBlank()) return false
        return lower.contains("verification code") ||
            lower.contains("login code") ||
            lower.contains("enter your code") ||
            lower.contains("your code") ||
            lower.contains("send the code") ||
            lower.contains("the code was sent") ||
            lower.contains("one-time") ||
            lower.contains("otp") ||
            lower.contains("pairing code") ||
            lower.contains("token")
    }

    fun isPasswordPrompt(botMessage: String): Boolean {
        val lower = botMessage.lowercase(Locale.US)
        if (lower.isBlank()) return false
        return lower.contains("password") ||
            lower.contains("passcode") ||
            lower.contains("2fa") ||
            lower.contains("two-factor")
    }

    fun isPhoneNumberPrompt(botMessage: String): Boolean {
        val lower = botMessage.lowercase(Locale.US)
        if (lower.isBlank()) return false
        if (isVerificationCodePrompt(botMessage) || isPasswordPrompt(botMessage)) return false

        return lower.contains("phone number") ||
            lower.contains("numero di telefono") ||
            lower.contains("enter your phone") ||
            lower.contains("your phone") ||
            lower.contains("mobile number") ||
            lower.contains("e.164")
    }

    fun composePhoneNumber(dialCode: String, rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("+")) {
            val digits = trimmed.drop(1).filter { it.isDigit() }
            return if (digits.isNotEmpty()) "+$digits" else ""
        }
        if (trimmed.startsWith("00")) {
            val digits = trimmed.drop(2).filter { it.isDigit() }
            return if (digits.isNotEmpty()) "+$digits" else ""
        }
        val localDigits = trimmed.filter { it.isDigit() }
        if (localDigits.isEmpty()) return ""
        val prefixDigits = dialCode.filter { it.isDigit() }
        return "+$prefixDigits$localDigits"
    }
}
