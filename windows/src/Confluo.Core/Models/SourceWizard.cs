using System.Text.RegularExpressions;

namespace Confluo.Core.Models;

public sealed record CountryDialPrefix(string Iso, string Name, string DialCode)
{
    public static IReadOnlyList<CountryDialPrefix> Common { get; } = new CountryDialPrefix[]
    {
        new("IT", "Italia", "+39"),
        new("CH", "Svizzera", "+41"),
        new("FR", "Francia", "+33"),
        new("DE", "Germania", "+49"),
        new("ES", "Spagna", "+34"),
        new("GB", "Regno Unito", "+44"),
        new("US", "Stati Uniti", "+1"),
        new("AT", "Austria", "+43"),
        new("BE", "Belgio", "+32"),
        new("NL", "Paesi Bassi", "+31"),
        new("PT", "Portogallo", "+351"),
        new("PL", "Polonia", "+48"),
        new("RO", "Romania", "+40"),
        new("GR", "Grecia", "+30"),
        new("BR", "Brasile", "+55"),
    };
}

public sealed record SourceLogoutEntry(string Id, string Label);

public enum SourceWizardPromptKind
{
    PairingCode,
    PhoneInput,
    VerificationCode,
    EmailOrUsername,
    Password,
    BrowserFallbackChoice,
    MessengerFlowChoice,
    WebLogin,
    GenericInput,
}

public sealed record SourceWizardPrompt(
    SourceWizardPromptKind Kind,
    string Instruction = "",
    string FieldLabel = "",
    string? Code = null,
    bool IsTwoFactor = false,
    string? AuthorizeUrl = null,
    bool PreferMessengerDomain = false,
    IReadOnlyList<string>? Options = null);

public enum SourceWizardStepKind
{
    ManageConnected,
    SelectLogoutLogin,
    ChoosingMethod,
    Connecting,
    WaitingReply,
    ShowingQr,
    Prompt,
    Success,
    DisconnectSuccess,
    Error,
}

public sealed record SourceWizardState(
    BridgeNetwork Network,
    string? RoomId,
    SourceWizardStepKind Step,
    long StartedMs,
    string? LastCommand = null,
    byte[]? QrImageBytes = null,
    SourceWizardPrompt? Prompt = null,
    string? AccountLabel = null,
    string? ErrorMessage = null,
    IReadOnlyList<SourceLogoutEntry>? LogoutLogins = null);

public enum SourceWizardReplyKind
{
    Ignore,
    ManagementRoomReady,
    NeedsManagementRoom,
    CancelConfirmed,
    OngoingLogin,
    LoginSuccess,
    LogoutSuccess,
    SelectLogoutLogin,
    ShowQr,
    Prompt,
}

public sealed record SourceWizardReplyAction(
    SourceWizardReplyKind Kind,
    string? CancelCommand = null,
    string? AccountLabel = null,
    string? MxcUrl = null,
    IReadOnlyList<SourceLogoutEntry>? LogoutLogins = null,
    SourceWizardPrompt? Prompt = null);

public static class SourceWizardParser
{
    private static readonly Regex HyphenPairingCodeRegex = new(@"\b([A-Z0-9]{4}-[A-Z0-9]{4})\b", RegexOptions.Compiled);
    private static readonly Regex BacktickCodeRegex = new(@"`([A-Za-z0-9_-]{6,32})`", RegexOptions.Compiled);
    private static readonly Regex EbayAuthUrlRegex = new(@"https://auth(?:\.sandbox)?\.ebay\.com/oauth2/authorize\?\S+", RegexOptions.Compiled);
    private static readonly HashSet<string> IgnoredTokens = new(StringComparer.OrdinalIgnoreCase)
    {
        "login", "login-qr", "login_qr", "cancel", "logout", "list-logins",
    };

    public static bool SupportsQrAndPhone(BridgeNetwork network) => network is
        BridgeNetwork.WhatsApp or
        BridgeNetwork.Telegram or
        BridgeNetwork.Signal or
        BridgeNetwork.GoogleMessages;

    public static bool SupportsWebLogin(BridgeNetwork network) => network is
        BridgeNetwork.LinkedIn or
        BridgeNetwork.Messenger or
        BridgeNetwork.Ebay or
        BridgeNetwork.Subito or
        BridgeNetwork.Vinted or
        BridgeNetwork.Airbnb or
        BridgeNetwork.Wallapop;

    public static string? GetBridgeCommandPrefix(BridgeNetwork network) => network switch
    {
        BridgeNetwork.WhatsApp => "!wa",
        BridgeNetwork.Telegram => "!tg",
        BridgeNetwork.Signal => "!signal",
        BridgeNetwork.Messenger => "!meta",
        BridgeNetwork.Instagram => "!ig",
        BridgeNetwork.GoogleMessages => "!gm",
        BridgeNetwork.Discord => "!discord",
        BridgeNetwork.Slack => "!slack",
        BridgeNetwork.LinkedIn => "!linkedin",
        BridgeNetwork.Subito => "!subito",
        BridgeNetwork.Vinted => "!vinted",
        BridgeNetwork.Ebay => "!ebay",
        BridgeNetwork.Airbnb => "!airbnb",
        BridgeNetwork.Wallapop => "!wallapop",
        _ => null,
    };

    /// <summary>
    /// Desktop-first immediate start command:
    /// QR-capable messaging apps start straight into QR (with a 1-click switch to phone),
    /// single-method sources start immediately without a redundant chooser dialog.
    /// </summary>
    public static string? GetDesktopImmediateStartCommand(BridgeNetwork network) => network switch
    {
        BridgeNetwork.WhatsApp or BridgeNetwork.Telegram or BridgeNetwork.Signal or BridgeNetwork.GoogleMessages => "login qr",
        BridgeNetwork.Instagram => null,
        BridgeNetwork.LinkedIn => "login cookies",
        _ => "login",
    };

    public static string ComposePhoneNumber(string dialCode, string rawInput)
    {
        var trimmed = rawInput.Trim();
        if (string.IsNullOrEmpty(trimmed))
        {
            return string.Empty;
        }

        if (trimmed.StartsWith('+'))
        {
            var digits = new string(trimmed.Where(char.IsDigit).ToArray());
            return digits.Length == 0 ? string.Empty : "+" + digits;
        }

        if (trimmed.StartsWith("00", StringComparison.Ordinal))
        {
            var digits = new string(trimmed[2..].Where(char.IsDigit).ToArray());
            return digits.Length == 0 ? string.Empty : "+" + digits;
        }

        var localDigits = new string(trimmed.Where(char.IsDigit).ToArray());
        if (localDigits.Length == 0)
        {
            return string.Empty;
        }

        var prefix = dialCode.Trim();
        return prefix.StartsWith('+') ? prefix + localDigits : "+" + prefix + localDigits;
    }

    public static string? ExtractPairingCode(string message)
    {
        if (string.IsNullOrWhiteSpace(message))
        {
            return null;
        }

        var hyphenMatch = HyphenPairingCodeRegex.Match(message);
        if (hyphenMatch.Success)
        {
            return hyphenMatch.Groups[1].Value;
        }

        foreach (Match m in BacktickCodeRegex.Matches(message))
        {
            var candidate = m.Groups[1].Value;
            if (!candidate.StartsWith('!') && !IgnoredTokens.Contains(candidate))
            {
                return candidate;
            }
        }

        return null;
    }

    public static string? ExtractConnectedAccountLabel(string? message)
    {
        if (string.IsNullOrWhiteSpace(message))
        {
            return null;
        }

        var idx = message.IndexOf("logged in as ", StringComparison.OrdinalIgnoreCase);
        if (idx < 0)
        {
            return null;
        }

        var tail = message[(idx + "logged in as ".Length)..];
        var firstLine = tail.Split('\n', '\r')[0];
        var beforeParen = firstLine.Split('(')[0];
        var cleaned = beforeParen.Trim().TrimEnd('.', '!', ',', ';').Trim();
        if (string.IsNullOrEmpty(cleaned) || cleaned.Length > 64 || cleaned.StartsWith('@'))
        {
            return null;
        }

        return cleaned;
    }

    public static IReadOnlyList<SourceLogoutEntry> ParseBridgeLogins(string message)
    {
        var entries = new List<SourceLogoutEntry>();
        foreach (var rawLine in message.Split('\n'))
        {
            var line = rawLine.Trim().TrimStart('*', '-', '•', ' ', '\t');
            var start = line.IndexOf('`');
            if (start < 0)
            {
                continue;
            }

            var end = line.IndexOf('`', start + 1);
            if (end <= start + 1)
            {
                continue;
            }

            var id = line[(start + 1)..end].Trim();
            if (string.IsNullOrEmpty(id) || id.Contains(' '))
            {
                continue;
            }

            var rest = line[(end + 1)..].Trim().TrimStart('(', ':', '-', ' ').TrimEnd(')').Trim();
            entries.Add(new SourceLogoutEntry(id, string.IsNullOrEmpty(rest) ? id : rest));
        }

        return entries;
    }

    public static SourceWizardPrompt ParsePrompt(BridgeNetwork network, string rawMessage)
    {
        var text = rawMessage.Trim();
        var lower = text.ToLowerInvariant();
        var displayName = network.GetInfo().DisplayName;

        if (lower.Contains("continue in browser"))
        {
            return new SourceWizardPrompt(SourceWizardPromptKind.BrowserFallbackChoice);
        }

        if (network == BridgeNetwork.Messenger && lower.Contains("specify a login flow"))
        {
            var opts = new[] { "facebook", "messenger" }.Where(o => lower.Contains(o)).ToList();
            if (opts.Count > 0)
            {
                return new SourceWizardPrompt(SourceWizardPromptKind.MessengerFlowChoice, Options: opts);
            }
        }

        if (network == BridgeNetwork.Ebay)
        {
            var ebayMatch = EbayAuthUrlRegex.Match(text);
            if (ebayMatch.Success)
            {
                var url = ebayMatch.Value.TrimEnd('.', ',', ';', ')', ']');
                return new SourceWizardPrompt(SourceWizardPromptKind.WebLogin, AuthorizeUrl: url);
            }
        }

        var isCookiePrompt = !lower.Contains("specify a login flow") &&
            (lower.Contains("cookie") || lower.Contains("li_at") || lower.Contains("jsessionid") ||
             lower.Contains("curl") || lower.Contains("json"));

        if (isCookiePrompt && SupportsWebLogin(network))
        {
            return new SourceWizardPrompt(
                SourceWizardPromptKind.WebLogin,
                PreferMessengerDomain: lower.Contains("messenger.com"));
        }

        var pairingCode = ExtractPairingCode(text);
        if (pairingCode is not null)
        {
            var instruction = network switch
            {
                BridgeNetwork.WhatsApp =>
                    "Apri WhatsApp sul telefono → Dispositivi collegati → Collega un dispositivo → tocca «Collega con numero di telefono» e inserisci questo codice.",
                BridgeNetwork.Signal =>
                    "Apri Signal sul telefono → Impostazioni → Dispositivi collegati e inserisci questo codice.",
                _ =>
                    $"Apri {displayName} sul telefono e inserisci questo codice per completare il collegamento.",
            };
            return new SourceWizardPrompt(SourceWizardPromptKind.PairingCode, Instruction: instruction, Code: pairingCode);
        }

        if (!isCookiePrompt && (lower.Contains("email") || lower.Contains("username")))
        {
            return new SourceWizardPrompt(
                SourceWizardPromptKind.EmailOrUsername,
                Instruction: $"Inserisci l'email o il nome utente del tuo account {displayName}.",
                FieldLabel: "Email o nome utente");
        }

        if (!isCookiePrompt && (lower.Contains("phone number") || lower.Contains("numero di telefono") ||
                                lower.Contains("international format") || lower.Contains("e.164")))
        {
            return new SourceWizardPrompt(
                SourceWizardPromptKind.PhoneInput,
                Instruction: $"Inserisci il numero di telefono associato al tuo account {displayName}.",
                FieldLabel: "Numero di telefono");
        }

        if (!isCookiePrompt && (lower.Contains("password") || lower.Contains("2fa") || lower.Contains("two-factor")))
        {
            var is2Fa = lower.Contains("2fa") || lower.Contains("two-factor");
            return new SourceWizardPrompt(
                SourceWizardPromptKind.Password,
                Instruction: is2Fa
                    ? $"Inserisci la password di verifica in due passaggi (2FA) del tuo account {displayName}."
                    : $"Inserisci la password del tuo account {displayName}.",
                FieldLabel: is2Fa ? "Password 2FA" : "Password",
                IsTwoFactor: is2Fa);
        }

        if (!isCookiePrompt && (lower.Contains("verification code") || lower.Contains("login code") ||
                                lower.Contains("enter the code") || lower.Contains("codice di verifica") ||
                                lower.Contains("otp")))
        {
            if (network == BridgeNetwork.Telegram)
            {
                return new SourceWizardPrompt(
                    SourceWizardPromptKind.VerificationCode,
                    Instruction: "Apri Telegram sul telefono: troverai un messaggio di servizio con il codice di accesso. Inseriscilo qui sotto.",
                    FieldLabel: "Codice Telegram");
            }

            return new SourceWizardPrompt(
                SourceWizardPromptKind.VerificationCode,
                Instruction: $"Inserisci il codice di verifica che hai ricevuto da {displayName}.",
                FieldLabel: "Codice di verifica");
        }

        if (network is BridgeNetwork.LinkedIn or BridgeNetwork.Messenger)
        {
            return new SourceWizardPrompt(
                SourceWizardPromptKind.WebLogin,
                PreferMessengerDomain: lower.Contains("messenger.com"));
        }

        return new SourceWizardPrompt(
            SourceWizardPromptKind.GenericInput,
            Instruction: $"Inserisci il dato richiesto per completare l'accesso a {displayName}.",
            FieldLabel: "Codice o token di accesso");
    }

    public static SourceWizardReplyAction ClassifyBotMessage(
        BridgeNetwork network,
        ChatMessage message,
        string? lastCommand,
        bool awaitingManagementRoom,
        bool awaitingCancel)
    {
        if (message.IsOwn)
        {
            return new SourceWizardReplyAction(SourceWizardReplyKind.Ignore);
        }

        var body = message.Body.Trim();
        var lower = body.ToLowerInvariant();
        if (lower.StartsWith("hello, i'm a ", StringComparison.Ordinal))
        {
            return new SourceWizardReplyAction(SourceWizardReplyKind.Ignore);
        }

        if (awaitingManagementRoom)
        {
            if (lower.Contains("management room updated") ||
                (lower.Contains("management room") && !lower.Contains("not your management room")))
            {
                return new SourceWizardReplyAction(SourceWizardReplyKind.ManagementRoomReady);
            }

            return new SourceWizardReplyAction(SourceWizardReplyKind.Ignore);
        }

        if (lower.Contains("not your management room"))
        {
            return new SourceWizardReplyAction(SourceWizardReplyKind.NeedsManagementRoom);
        }

        if (awaitingCancel)
        {
            if (lower.Contains("cancelled") || lower.Contains("canceled") ||
                lower.Contains("no login") || lower.Contains("no ongoing") || lower.Contains("aborted"))
            {
                return new SourceWizardReplyAction(SourceWizardReplyKind.CancelConfirmed);
            }

            return new SourceWizardReplyAction(SourceWizardReplyKind.Ignore);
        }

        if (lower.Contains("already have a login in progress") ||
            lower.Contains("login already in progress") ||
            lower.Contains("another login is already in progress"))
        {
            return new SourceWizardReplyAction(SourceWizardReplyKind.OngoingLogin, CancelCommand: "cancel");
        }

        var isLogoutCmd = lastCommand?.Trim().StartsWith("logout", StringComparison.OrdinalIgnoreCase) == true;
        var isLogoutConfirmed = lower.Contains("successfully logged out") ||
            lower.Contains("you have been logged out") ||
            lower.Contains("logout successful") ||
            (isLogoutCmd && (
                lower.Contains("logged out") || lower.Contains("not logged in") ||
                lower.Contains("no logins") || lower.Contains("no active logins") ||
                lower.Contains("don't have any logins") || lower.Contains("have no logins") ||
                lower.Contains("deleted login") || lower.Contains("removed login") ||
                lower.Contains("scollegat")));
        if (isLogoutConfirmed)
        {
            return new SourceWizardReplyAction(SourceWizardReplyKind.LogoutSuccess);
        }

        if (isLogoutCmd && (lower.Contains("your logins:") || lower.Contains("logout <login id>")))
        {
            var logins = ParseBridgeLogins(body);
            if (logins.Count > 0)
            {
                return new SourceWizardReplyAction(SourceWizardReplyKind.SelectLogoutLogin, LogoutLogins: logins);
            }
            return new SourceWizardReplyAction(SourceWizardReplyKind.LogoutSuccess);
        }

        if (lower.Contains("successfully logged in") ||
            lower.Contains("logged in as") ||
            lower.Contains("already logged in"))
        {
            return new SourceWizardReplyAction(
                SourceWizardReplyKind.LoginSuccess,
                AccountLabel: ExtractConnectedAccountLabel(body));
        }

        if (message.Kind == MessageKind.Image && !string.IsNullOrEmpty(message.MediaMxcUri))
        {
            return new SourceWizardReplyAction(SourceWizardReplyKind.ShowQr, MxcUrl: message.MediaMxcUri);
        }

        return new SourceWizardReplyAction(SourceWizardReplyKind.Prompt, Prompt: ParsePrompt(network, body));
    }
}
