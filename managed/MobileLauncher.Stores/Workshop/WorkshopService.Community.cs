using System.Net;
using System.Security.Cryptography;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using SteamKit2;
using SteamKit2.Internal;

namespace MobileLauncher.Stores.Workshop;

internal static partial class WorkshopService
{
    private static readonly Regex CommentBlockRegex = new(@"<div[^>]*class=""commentthread_comment\b[^""]*""[^>]*>(.*?)(?=<div[^>]*class=""commentthread_comment\b|$)", RegexOptions.Singleline | RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex AuthorNameRegex = new(@"class=""hoverunderline commentthread_author_link""[^>]*>\s*(?:<bdi>)?(.*?)(?:</bdi>)?\s*</a>", RegexOptions.Singleline | RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex TimestampRegex = new(@"class=""commentthread_comment_timestamp""[^>]*>(.*?)</span>", RegexOptions.Singleline | RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex AvatarRegex = new(@"class=""commentthread_comment_avatar"".*?<img[^>]*src=""([^""]+)""", RegexOptions.Singleline | RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex CommentTextRegex = new(@"class=""commentthread_comment_text""[^>]*>(.*?)</div>", RegexOptions.Singleline | RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex BrTagRegex = new(@"<br\s*/?>", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex HtmlTagRegex = new(@"<[^>]+>", RegexOptions.Compiled);

    internal static async Task<JsonObject> GetChangeHistoryAsync(SteamClient client, ulong publishedFileId, uint count, CancellationToken ct)
    {
        if (publishedFileId == 0) throw new ArgumentOutOfRangeException(nameof(publishedFileId));
        var unified = client.GetHandler<SteamUnifiedMessages>() ?? throw new IOException("Steam Workshop is unavailable.");
        var service = unified.CreateService<PublishedFile>();
        var req = new CPublishedFile_GetChangeHistory_Request
        {
            publishedfileid = publishedFileId,
            total_only = false,
            startindex = 0,
            count = Math.Clamp(count, 1u, 30u),
        };
        var resp = await service.GetChangeHistory(req).ToTask().WaitAsync(ct);
        if (resp.Result != EResult.OK) throw new IOException($"Failed to read Steam change history: {resp.Result}");

        var changes = new JsonArray();
        foreach (var entry in resp.Body.changes ?? [])
        {
            changes.Add(new JsonObject
            {
                ["timestamp"] = entry.timestamp,
                ["description"] = entry.change_description ?? "",
            });
        }
        return new JsonObject
        {
            ["id"] = publishedFileId.ToString(),
            ["total"] = resp.Body.total,
            ["changes"] = changes,
        };
    }

    internal static async Task<JsonObject> VoteAsync(SteamClient client, ulong publishedFileId, bool voteUp, CancellationToken ct)
    {
        if (publishedFileId == 0) throw new ArgumentOutOfRangeException(nameof(publishedFileId));
        var unified = client.GetHandler<SteamUnifiedMessages>() ?? throw new IOException("Steam Workshop is unavailable.");
        var service = unified.CreateService<PublishedFile>();
        var resp = await service.Vote(new CPublishedFile_Vote_Request
        {
            publishedfileid = publishedFileId,
            vote_up = voteUp,
        }).ToTask().WaitAsync(ct);
        if (resp.Result != EResult.OK) throw new IOException($"Steam vote failed: {resp.Result}");
        return new JsonObject { ["ok"] = true, ["voteUp"] = voteUp };
    }

    internal static async Task<JsonObject> GetCommentsAsync(ulong creatorSteamId64, ulong publishedFileId, uint start, uint count, CancellationToken ct)
    {
        if (creatorSteamId64 == 0 || publishedFileId == 0)
            throw new ArgumentException("Missing Workshop creator or item ID");
        var safeCount = Math.Clamp(count, 1u, 30u);
        var url = $"https://steamcommunity.com/comment/PublishedFile_Public/render/{creatorSteamId64}/{publishedFileId}/?start={start}&count={safeCount}";
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(20) };
        http.DefaultRequestHeaders.TryAddWithoutValidation("User-Agent", "tML-Pocket-Launcher");
        using var resp = await http.GetAsync(url, ct);
        resp.EnsureSuccessStatusCode();
        var raw = await resp.Content.ReadAsStringAsync(ct);
        var json = JsonNode.Parse(raw)?.AsObject() ?? throw new IOException("Could not parse Steam comments");
        if (json["success"]?.GetValue<bool>() != true)
            throw new IOException(json["error"]?.GetValue<string>() ?? "Could not read Steam comments");

        var total = json["total_count"]?.GetValue<int>() ?? 0;
        var html = json["comments_html"]?.GetValue<string>() ?? "";
        var comments = ParseCommentsHtml(html);
        return new JsonObject
        {
            ["total"] = total,
            ["start"] = start,
            ["count"] = safeCount,
            ["comments"] = comments,
        };
    }

    internal static async Task<JsonObject> PostCommentAsync(
        SteamClient client,
        string refreshToken,
        ulong creatorSteamId64,
        ulong publishedFileId,
        string text,
        CancellationToken ct)
    {
        var trimmed = text?.Trim() ?? "";
        if (trimmed.Length is 0 or > 1000) throw new ArgumentException("Comments must contain 1–1000 characters");
        var steamId64 = client.SteamID?.ConvertToUInt64()
            ?? throw new InvalidOperationException("Sign in with a Steam account first");
        var unified = client.GetHandler<SteamUnifiedMessages>()
            ?? throw new IOException("Steam authentication service unavailable");
        var auth = unified.CreateService<Authentication>();
        var tokenResp = await auth.GenerateAccessTokenForApp(new CAuthentication_AccessToken_GenerateForApp_Request
        {
            refresh_token = refreshToken,
            steamid = steamId64,
        }).ToTask().WaitAsync(ct);
        if (tokenResp.Result != EResult.OK || string.IsNullOrWhiteSpace(tokenResp.Body.access_token))
            throw new IOException($"Could not get the Steam Community token: {tokenResp.Result}");

        var sessionId = Convert.ToHexString(RandomNumberGenerator.GetBytes(12)).ToLowerInvariant();
        var loginCookie = $"{steamId64}%7C%7C{Uri.EscapeDataString(tokenResp.Body.access_token)}";
        var url = $"https://steamcommunity.com/comment/PublishedFile_Public/post/{creatorSteamId64}/{publishedFileId}/";

        using var handler = new HttpClientHandler { UseCookies = false };
        using var http = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(20) };
        using var req = new HttpRequestMessage(HttpMethod.Post, url);
        req.Headers.TryAddWithoutValidation("Cookie", $"sessionid={sessionId}; steamLoginSecure={loginCookie}");
        req.Headers.TryAddWithoutValidation("Referer", $"https://steamcommunity.com/sharedfiles/filedetails/?id={publishedFileId}");
        req.Headers.TryAddWithoutValidation("Origin", "https://steamcommunity.com");
        req.Headers.TryAddWithoutValidation("User-Agent", "tML-Pocket-Launcher");
        req.Content = new FormUrlEncodedContent(new Dictionary<string, string>
        {
            ["comment"] = trimmed,
            ["count"] = "15",
            ["sessionid"] = sessionId,
            ["feature2"] = "-1",
        });

        using var resp = await http.SendAsync(req, ct);
        var raw = await resp.Content.ReadAsStringAsync(ct);
        JsonObject? json = null;
        try { json = JsonNode.Parse(raw)?.AsObject(); } catch { }
        if (json == null)
            throw new IOException($"Steam comment submission failed (HTTP {(int)resp.StatusCode})");
        if (json["success"]?.GetValue<bool>() != true)
        {
            var err = json["error"]?.GetValue<string>();
            throw new IOException(string.IsNullOrWhiteSpace(err) ? "Steam rejected the comment. Check account permissions or try again later." : err);
        }
        var total = json["total_count"]?.GetValue<int>() ?? 0;
        var html = json["comments_html"]?.GetValue<string>() ?? "";
        return new JsonObject
        {
            ["ok"] = true,
            ["total"] = total,
            ["comments"] = ParseCommentsHtml(html),
        };
    }

    private static JsonArray ParseCommentsHtml(string html)
    {
        var list = new JsonArray();
        foreach (Match block in CommentBlockRegex.Matches(html))
        {
            var inner = block.Groups[1].Value;
            var authorMatch = AuthorNameRegex.Match(inner);
            var timeMatch = TimestampRegex.Match(inner);
            var textMatch = CommentTextRegex.Match(inner);
            if (!textMatch.Success) continue;

            var avatarMatch = AvatarRegex.Match(inner);
            var isCreator = inner.Contains("commentthread_author_badge", StringComparison.OrdinalIgnoreCase)
                || inner.Contains("workshop_author_badge", StringComparison.OrdinalIgnoreCase)
                || inner.Contains("commentthread_comment_author_icon", StringComparison.OrdinalIgnoreCase);

            var rawText = BrTagRegex.Replace(textMatch.Groups[1].Value, "\n");
            var cleanText = WebUtility.HtmlDecode(HtmlTagRegex.Replace(rawText, "")).Trim();
            var author = authorMatch.Success
                ? WebUtility.HtmlDecode(HtmlTagRegex.Replace(authorMatch.Groups[1].Value, "")).Trim()
                : "Steam User";
            var time = timeMatch.Success
                ? WebUtility.HtmlDecode(HtmlTagRegex.Replace(timeMatch.Groups[1].Value, "")).Trim()
                : "";

            list.Add(new JsonObject
            {
                ["author"] = author,
                ["timestamp"] = time,
                ["isCreator"] = isCreator,
                ["avatar"] = avatarMatch.Success ? WebUtility.HtmlDecode(avatarMatch.Groups[1].Value) : "",
                ["text"] = cleanText,
            });
        }
        return list;
    }
}
