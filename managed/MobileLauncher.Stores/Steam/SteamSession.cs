using System.Text.Json.Nodes;
using MobileLauncher.Stores.Storage;
using SteamKit2;
using SteamKit2.Authentication;
using SteamKit2.CDN;

namespace MobileLauncher.Stores.Steam;

internal sealed class SteamSession : IAuthenticator, IDisposable
{
    private const uint Terraria = 105600;
    private static readonly SteamRoute[] Routes = [new(ProtocolTypes.WebSocket), new(ProtocolTypes.Tcp),
        new(ProtocolTypes.WebSocket, true), new(ProtocolTypes.Tcp, true)];
    private SteamRoute workshopRoute = new(ProtocolTypes.WebSocket, true);
    private readonly Func<SteamRoute, ISteamConnection> connectionFactory;
    private readonly Func<CancellationToken, Task> retryDelay;
    private readonly object sync = new();
    private readonly SemaphoreSlim workshopConnectionGate = new(1, 1);
    private ISteamConnection? connection;
    private ISteamConnection? workshopConnection;
    private SteamRoute? workshopConnectionRoute;
    private TaskCompletionSource<string>? guard;
    private CancellationTokenSource? loginCancellation;
    private Task? loginTask;
    private int generation;
    private string lastFailure = "";
    private readonly Queue<string> diagnostics = new();
    private string phase = "signedOut", message = "Signed out", account = "", refreshToken = "", qrChallenge = "";
    private bool owned;
    private bool retryOnResume;

    public SteamSession() : this(route => new SteamConnection(route), ct => Task.Delay(1000, ct)) { }

    internal SteamSession(Func<SteamRoute, ISteamConnection> connectionFactory, Func<CancellationToken, Task> retryDelay)
    {
        this.connectionFactory = connectionFactory;
        this.retryDelay = retryDelay;
    }

    public JsonObject Snapshot(bool credentials = false)
    {
        lock (sync)
        {
            var result = new JsonObject { ["phase"] = phase, ["message"] = message, ["account"] = account, ["owned"] = owned };
            result["steamId"] = connection?.Client?.SteamID?.ConvertToUInt64().ToString() ?? "";
            if (phase == "ready" && connection is { } current)
            {
                result["displayName"] = current.Client?.GetHandler<SteamFriends>()?.GetPersonaName() ?? "";
                result["avatarUrl"] = current.AvatarUrl;
            }
            result["canReconnect"] = refreshToken.Length > 0 && phase is "error" or "disconnected";
            result["diagnostics"] = string.Join('\n', diagnostics);
            result["qrChallenge"] = qrChallenge;
            if (credentials && refreshToken.Length > 0) result["credentials"] = new JsonObject { ["username"] = account, ["refreshToken"] = refreshToken };
            return result;
        }
    }

    public void Begin(JsonObject args)
    {
        lock (sync)
        {
            if (loginTask is { IsCompleted: false } && !loginCancellation!.IsCancellationRequested)
                throw new InvalidOperationException("Steam sign-in is already in progress.");
            var username = args["username"]?.GetValue<string>()?.Trim() ?? "";
            var password = args["password"]?.GetValue<string>() ?? "";
            var token = args["refreshToken"]?.GetValue<string>() ?? "";
            if (username.Length is 0 or > 128 || (password.Length == 0 && token.Length == 0))
                throw new ArgumentException("Enter your Steam account name and password.");
            loginCancellation?.Cancel();
            loginCancellation = new CancellationTokenSource(TimeSpan.FromMinutes(5));
            connection?.Dispose(); connection = null;
            ClearWorkshopConnectionLocked()?.Dispose();
            phase = "connecting"; message = "Connecting to Steam…"; owned = false; refreshToken = token; account = username; qrChallenge = "";
            diagnostics.Clear(); lastFailure = "";
            retryOnResume = false;
            var attempt = ++generation;
            var ct = loginCancellation.Token;
            loginTask = Task.Run(() => LoginAsync(username, password, token, attempt, ct, qr: false));
        }
    }

    public void BeginQr()
    {
        lock (sync)
        {
            if (loginTask is { IsCompleted: false } && !loginCancellation!.IsCancellationRequested)
                throw new InvalidOperationException("Steam sign-in is already in progress.");
            loginCancellation?.Cancel();
            loginCancellation = new CancellationTokenSource(TimeSpan.FromMinutes(5));
            connection?.Dispose(); connection = null;
            ClearWorkshopConnectionLocked()?.Dispose();
            phase = "connecting"; message = "Connecting to Steam…"; owned = false; refreshToken = ""; account = ""; qrChallenge = "";
            diagnostics.Clear(); lastFailure = "";
            retryOnResume = false;
            var attempt = ++generation;
            var ct = loginCancellation.Token;
            loginTask = Task.Run(() => LoginAsync("", "", "", attempt, ct, qr: true));
        }
    }

    private async Task LoginAsync(string username, string password, string token, int attempt, CancellationToken ct, bool qr)
    {
        try
        {
            for (var index = 0; index < Routes.Length; index++)
            {
                ct.ThrowIfCancellationRequested();
                var route = Routes[index];
                ISteamConnection? current = null;
                try
                {
                    SetPhase(attempt, "connecting", $"Connecting to Steam · {route.Label} ({index + 1}/{Routes.Length})");
                    current = connectionFactory(route);
                    lock (sync) { ct.ThrowIfCancellationRequested(); connection = current; }
                    var captured = current;
                    current.Disconnected += failure => OnDisconnected(captured, attempt, failure);
                    await current.ConnectAsync(ct);
                    if (qr)
                    {
                        SetPhase(attempt, "qr", "Scan the QR code with the Steam mobile app");
                        var authenticated = await current.AuthenticateViaQrAsync(this, url =>
                        {
                            lock (sync)
                            {
                                if (attempt == generation) qrChallenge = url;
                            }
                        }, ct);
                        username = authenticated.Account; token = authenticated.RefreshToken; password = "";
                        lock (sync)
                        {
                            ct.ThrowIfCancellationRequested();
                            if (attempt != generation) return;
                            account = username; refreshToken = token; qrChallenge = "";
                        }
                        SetPhase(attempt, "authenticating", "Authentication complete. Starting a Steam session…");
                    }
                    else
                    {
                        if (token.Length == 0)
                        {
                            SetPhase(attempt, "authenticating", "Connected to Steam. Verifying your account…");
                            var authenticated = await current.AuthenticateAsync(username, password, this, ct);
                            username = authenticated.Account; token = authenticated.RefreshToken; password = "";
                            lock (sync)
                            {
                                ct.ThrowIfCancellationRequested();
                                if (attempt != generation) return;
                                account = username; refreshToken = token;
                            }
                        }
                        SetPhase(attempt, "authenticating", "Authentication complete. Starting a Steam session…");
                    }
                    await current.LogOnAsync(username, token, ct);
                    var hasGame = await current.OwnsTerrariaAsync(ct);
                    lock (sync)
                    {
                        ct.ThrowIfCancellationRequested();
                        if (attempt != generation) return;
                        if (connection != current || !current.IsConnected) throw new SteamConnectionException("Steam disconnected while establishing the session.");
                        owned = hasGame;
                        phase = "ready"; message = owned ? "You own Terraria and can download its assets" : "Signed in. This account does not have a Terraria license that allows downloads.";
                        Record($"Session connected · {route.Label}");
                    }
                    return;
                }
                catch (Exception failure) when (IsTransient(failure) && index < Routes.Length - 1 && !ct.IsCancellationRequested)
                {
                    lock (sync)
                    {
                        if (attempt != generation) return;
                        lastFailure = SafeError(failure);
                        Record($"{route.Label} · {lastFailure}");
                        guard?.TrySetCanceled(); guard = null;
                        qrChallenge = "";
                        if (connection == current) connection = null;
                    }
                    current?.Dispose(); current = null;
                    await retryDelay(ct);
                }
                finally
                {
                    lock (sync) if (connection != current) current?.Dispose();
                }
            }
        }
        catch (Exception error)
        {
            lock (sync)
            {
                if (attempt != generation) return;
                phase = "error";
                retryOnResume = IsTransient(error);
                lastFailure = error is OperationCanceledException ? "Steam sign-in was canceled or timed out." : SafeError(error);
                message = $"Steam connection incomplete: {lastFailure}";
                Record(lastFailure);
                qrChallenge = "";
                connection?.Dispose(); connection = null;
            }
        }
        finally { password = ""; lock (sync) if (attempt == generation) { guard?.TrySetCanceled(); guard = null; } }
    }

    private void OnDisconnected(ISteamConnection current, int attempt, SteamConnectionException error)
    {
        lock (sync)
        {
            if (attempt != generation || connection != current) return;
            Record(error.Message);
            guard?.TrySetException(error); guard = null;
            if (phase != "ready") return;
            retryOnResume = error.Retryable;
            connection = null;
            if (error.Retryable && refreshToken.Length > 0)
            {
                phase = "reconnecting"; message = "Steam connection lost. Restoring your session…";
                StartReconnect();
            }
            else { phase = "disconnected"; message = error.Message; owned = false; }
            current.Dispose();
        }
    }

    public void Reconnect()
    {
        lock (sync)
        {
            if (phase is "connecting" or "reconnecting" or "authenticating" or "qr" or "email" or "device" or "confirmation") return;
            if (refreshToken.Length == 0) throw new InvalidOperationException("There is no Steam session to resume. Sign in again.");
            connection?.Dispose(); connection = null;
            StartReconnect();
        }
    }

    public void Resume()
    {
        lock (sync)
        {
            // Android may block sockets while backgrounded. Retry once on return
            // to the foreground, without repeating permanent authentication failures.
            if (retryOnResume && refreshToken.Length > 0 && phase is "error" or "disconnected")
                StartReconnect();
        }
    }

    public async Task<JsonObject> ProbeAsync(CancellationToken ct)
    {
        var results = new JsonArray();
        foreach (var route in Routes)
        {
            ct.ThrowIfCancellationRequested();
            using var probe = connectionFactory(route);
            try
            {
                await probe.ConnectAsync(ct);
                results.Add(new JsonObject { ["route"] = route.Label, ["ok"] = true });
                return new JsonObject { ["reachable"] = true, ["message"] = $"Steam is reachable · {route.Label}", ["attempts"] = results };
            }
            catch (Exception error) when (IsTransient(error) && !ct.IsCancellationRequested)
            {
                results.Add(new JsonObject { ["route"] = route.Label, ["ok"] = false, ["reason"] = SafeError(error) });
            }
        }
        return new JsonObject { ["reachable"] = false, ["message"] = "Steam is unreachable on this network. See the results for each connection method below.", ["attempts"] = results };
    }

    private void StartReconnect()
    {
        loginCancellation?.Cancel();
        loginCancellation = new CancellationTokenSource(TimeSpan.FromMinutes(3));
        var attempt = ++generation;
        var ct = loginCancellation.Token;
        var username = account;
        var token = refreshToken;
        phase = "reconnecting"; message = "Restoring your Steam session…";
        qrChallenge = "";
        loginTask = Task.Run(() => LoginAsync(username, "", token, attempt, ct, qr: false));
    }

    private static bool IsTransient(Exception error) => error is SteamConnectionException { Retryable: true } or TimeoutException or HttpRequestException or System.Net.Sockets.SocketException ||
        error is AuthenticationException auth && SteamConnection.CanRetry(auth.Result);
    private void Record(string text) { if (diagnostics.Count == 12) diagnostics.Dequeue(); diagnostics.Enqueue($"{DateTimeOffset.UtcNow:HH:mm:ss} {text}"); }
    private void SetPhase(int attempt, string value, string text) { lock (sync) { if (attempt == generation) { phase = value; message = text; } } }
    private async Task<string> RequestCode(string kind, string text, bool previousIncorrect)
    {
        var pending = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        lock (sync) { guard = pending; phase = kind; message = (previousIncorrect ? "Incorrect code. Try again. " : "") + text; }
        return await pending.Task.WaitAsync(loginCancellation!.Token);
    }
    public Task<string> GetDeviceCodeAsync(bool previousCodeWasIncorrect) => RequestCode("device", "Enter your Steam Guard code", previousCodeWasIncorrect);
    public Task<string> GetEmailCodeAsync(string email, bool previousCodeWasIncorrect) => RequestCode("email", "Enter the verification code Steam sent to your email", previousCodeWasIncorrect);
    public Task<bool> AcceptDeviceConfirmationAsync()
    {
        lock (sync)
        {
            // QR sign-in keeps the challenge visible until the mobile app scans and confirms it.
            if (phase != "qr")
            {
                phase = "confirmation";
                message = "Approve this sign-in in the Steam mobile app";
            }
        }
        return Task.FromResult(true);
    }
    public void SubmitCode(string code)
    {
        lock (sync)
        {
            if (guard == null || code.Trim().Length is < 4 or > 10) throw new ArgumentException("No verification code is pending, or the code format is invalid.");
            guard.TrySetResult(code.Trim()); guard = null; phase = "authenticating"; message = "Checking verification code…";
        }
    }
    public void Logout()
    {
        lock (sync)
        {
            generation++;
            loginCancellation?.Cancel(); guard?.TrySetCanceled(); guard = null;
            connection?.Dispose(); connection = null;
            ClearWorkshopConnectionLocked()?.Dispose();
            phase = "signedOut"; account = ""; refreshToken = ""; qrChallenge = ""; message = "Signed out"; owned = false;
            diagnostics.Clear(); lastFailure = "";
            retryOnResume = false;
        }
    }

    public void Dispose() => Logout();

    public async Task<bool> VerifyOwnershipAsync(CancellationToken ct)
    {
        ISteamConnection current;
        int attempt;
        lock (sync)
        {
            if (phase != "ready" || connection is not { IsConnected: true })
                throw new InvalidOperationException("Sign in or reconnect to Steam to verify Terraria ownership before launching with Steam assets.");
            current = connection;
            attempt = generation;
        }
        var hasGame = await current.OwnsTerrariaAsync(ct);
        lock (sync)
        {
            ct.ThrowIfCancellationRequested();
            if (attempt != generation || connection != current || phase != "ready" || !current.IsConnected)
                throw new InvalidOperationException("The Steam session changed. Reconnect to verify Terraria ownership again.");
            owned = hasGame;
            if (!hasGame) throw new InvalidOperationException("This account does not own Terraria. Switch to a Steam account that owns the game to use its assets.");
            return true;
        }
    }

    internal async Task<T> WithAuthenticatedConnectionAsync<T>(
        Func<ISteamConnection, string, CancellationToken, Task<T>> operation,
        CancellationToken ct)
    {
        ISteamConnection current;
        string token;
        int attempt;
        lock (sync)
        {
            if (phase != "ready" || connection is not { IsConnected: true } || refreshToken.Length == 0)
                throw new InvalidOperationException("Sign in to Steam or restore your connection to continue");
            current = connection;
            token = refreshToken;
            attempt = generation;
        }
        var result = await operation(current, token, ct);
        lock (sync)
        {
            if (attempt != generation || connection != current || phase != "ready" || !current.IsConnected)
                throw new InvalidOperationException("Steam session changed. Try again.");
        }
        return result;
    }

    internal async Task<T> WithWorkshopConnectionAsync<T>(
        Func<ISteamConnection, CancellationToken, Task<T>> operation,
        CancellationToken ct)
    {
        ISteamConnection? authenticated;
        bool signedOut;
        int attempt;
        lock (sync)
        {
            authenticated = phase == "ready" && connection is { IsConnected: true } ? connection : null;
            signedOut = phase == "signedOut";
            attempt = generation;
        }

        if (authenticated != null)
        {
            var result = await operation(authenticated, ct);
            lock (sync)
            {
                if (attempt != generation || connection != authenticated || phase != "ready" || !authenticated.IsConnected)
                    throw new InvalidOperationException("The Steam session changed. Try the Workshop operation again.");
            }
            return result;
        }

        if (!signedOut)
            throw new InvalidOperationException("Steam is disconnected. Reconnect and try the Workshop operation again.");

        var excludedRoutes = new HashSet<SteamRoute>();
        Exception? lastFailure = null;
        for (var index = 0; index < Routes.Length; index++)
        {
            ct.ThrowIfCancellationRequested();
            var (anonymous, route) = await GetAnonymousWorkshopConnectionAsync(attempt, excludedRoutes, ct);
            try
            {
                var result = await operation(anonymous, ct);
                lock (sync)
                {
                    if (attempt != generation || phase != "signedOut")
                        throw new InvalidOperationException("The Steam session changed. Try the Workshop operation again.");
                    if (!ReferenceEquals(workshopConnection, anonymous) || !anonymous.IsConnected)
                        throw new SteamConnectionException("Anonymous Steam Workshop connection lost");
                }
                return result;
            }
            catch (Exception failure) when (IsTransient(failure) && !ct.IsCancellationRequested)
            {
                lastFailure = failure;
                excludedRoutes.Add(route);
                RetireWorkshopConnection(anonymous);
            }
        }
        throw new IOException("Anonymous Workshop access failed. Sign in to Steam and try again.", lastFailure);
    }

    private async Task<(ISteamConnection Connection, SteamRoute Route)> GetAnonymousWorkshopConnectionAsync(
        int attempt,
        HashSet<SteamRoute> excludedRoutes,
        CancellationToken ct)
    {
        await workshopConnectionGate.WaitAsync(ct);
        try
        {
            ISteamConnection? retired;
            SteamRoute preferred;
            lock (sync)
            {
                if (attempt != generation || phase != "signedOut")
                    throw new InvalidOperationException("The Steam session changed. Try the Workshop operation again.");
                if (workshopConnection is { IsConnected: true } active &&
                    workshopConnectionRoute is { } activeRoute && !excludedRoutes.Contains(activeRoute))
                    return (active, activeRoute);
                retired = ClearWorkshopConnectionLocked();
                preferred = workshopRoute;
            }
            retired?.Dispose();

            Exception? lastFailure = null;
            foreach (var route in Routes.Prepend(preferred).Distinct().Where(route => !excludedRoutes.Contains(route)))
            {
                ct.ThrowIfCancellationRequested();
                var current = connectionFactory(route);
                current.Disconnected += _ => RetireWorkshopConnection(current);
                try
                {
                    await current.ConnectAsync(ct);
                    await current.LogOnAnonymousAsync(ct);
                    lock (sync)
                    {
                        if (attempt != generation || phase != "signedOut")
                            throw new InvalidOperationException("The Steam session changed. Try the Workshop operation again.");
                        if (!current.IsConnected)
                            throw new SteamConnectionException("Anonymous Steam Workshop connection lost");
                        workshopConnection = current;
                        workshopConnectionRoute = route;
                        workshopRoute = route;
                    }
                    return (current, route);
                }
                catch (Exception failure) when (IsTransient(failure) && !ct.IsCancellationRequested)
                {
                    lastFailure = failure;
                    current.Dispose();
                }
                catch
                {
                    current.Dispose();
                    throw;
                }
            }
            throw new IOException("Anonymous Workshop access failed. Sign in to Steam and try again.", lastFailure);
        }
        finally
        {
            workshopConnectionGate.Release();
        }
    }

    private ISteamConnection? ClearWorkshopConnectionLocked()
    {
        var retired = workshopConnection;
        workshopConnection = null;
        workshopConnectionRoute = null;
        return retired;
    }

    private void RetireWorkshopConnection(ISteamConnection current)
    {
        var retired = false;
        lock (sync)
        {
            if (ReferenceEquals(workshopConnection, current))
            {
                ClearWorkshopConnectionLocked();
                retired = true;
            }
        }
        if (retired) current.Dispose();
    }

    public async Task<string> DownloadAsync(string root, Action<string, int> progress, CancellationToken ct, string? installedContent = null)
    {
        await VerifyOwnershipAsync(ct);
        SteamClient client;
        lock (sync)
        {
            if (phase != "ready" || !owned || connection == null) throw new InvalidOperationException("Connect a Steam account that owns Terraria. If disconnected, use Reconnect.");
            client = connection.Client;
        }
        var apps = client.GetHandler<SteamApps>()!;
        var tokens = await apps.PICSGetAccessTokens(Terraria, null).ToTask().WaitAsync(ct);
        var access = tokens.AppTokens.GetValueOrDefault(Terraria);
        var product = await apps.PICSGetProductInfo(new SteamApps.PICSRequest(Terraria, access), null).ToTask().WaitAsync(ct);
        var app = (product.Results ?? throw new IOException("Steam did not return an app manifest.")).SelectMany(r => r.Apps).First(p => p.Key == Terraria).Value.KeyValues;
        var content = client.GetHandler<SteamContent>()!;
        var servers = await SteamCdnPool.CreateAsync(client, Terraria, ct);
        using var cdn = new Client(client);
        var directory = Path.Combine(root, "steam-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(directory);
        try
        {
            var selected = new List<(uint Id, byte[] Key, DepotManifest Manifest)>();
            foreach (var depot in app["depots"].Children)
            {
                if (!uint.TryParse(depot.Name, out var id)) continue;
                var os = depot["config"]["oslist"].Value ?? "";
                if (os.Length > 0 && !os.Split(',').Contains("linux")) continue;
                if (!ulong.TryParse(depot["manifests"]["public"]["gid"].Value, out var manifestId)) continue;
                ct.ThrowIfCancellationRequested();
                progress($"Steam: Reading asset manifest {id}", -1);
                var key = await apps.GetDepotDecryptionKey(id, Terraria).ToTask().WaitAsync(ct);
                if (key.Result != EResult.OK) throw new IOException($"Steam denied access to depot {id} ({key.Result}).");
                var code = await content.GetManifestRequestCode(id, Terraria, manifestId).WaitAsync(ct);
                if (code == 0) throw new IOException("Steam denied access to the manifest.");
                var manifest = await servers.FetchAsync(id,
                    (server, auth) => cdn.DownloadManifestAsync(id, manifestId, code, server, key.DepotKey, cdnAuthToken: auth), ct);
                selected.Add((id, key.DepotKey, manifest));
            }
            var files = selected.SelectMany(d => d.Manifest.Files!.Where(f => f.LinkTarget is null or "" &&
                (StoreFiles.ContentPath(f.FileName) != null || (StoreFiles.VersionProbePath(f.FileName) != null &&
                    f.TotalSize <= (f.FileName.Replace('\\', '/').EndsWith("/gameinfo", StringComparison.Ordinal) || f.FileName == "gameinfo" ? 20480UL : 64UL * 1024 * 1024))) &&
                !f.Flags.HasFlag(EDepotFileFlag.Directory))
                .Select(f => (d.Id, d.Key, File: f))).ToArray();
            var total = files.Aggregate(0UL, (n, f) => checked(n + f.File.TotalSize));
            if (total == 0 || total > 8UL * 1024 * 1024 * 1024) throw new InvalidDataException("The Steam asset manifest is empty or too large.");
            ulong done = 0;
            int verified = 0;
            var progressLock = new object();
            void Report(ulong received, bool fileComplete)
            {
                lock (progressLock)
                {
                    done += received;
                    if (fileComplete) verified++;
                    progress(FormattableString.Invariant($"Steam: Processed {done / 1048576d:F2}/{total / 1048576d:F2} MiB · {verified}/{files.Length} files verified"),
                        (int)(done * 85 / total));
                }
            }

            // Depots can overlay a path. Preserve manifest order for that path while fetching unrelated files together.
            var destinations = files.GroupBy(item => StoreFiles.Target(directory,
                StoreFiles.ContentPath(item.File.FileName) ?? StoreFiles.VersionProbePath(item.File.FileName)!),
                OperatingSystem.IsWindows() ? StringComparer.OrdinalIgnoreCase : StringComparer.Ordinal)
                .OrderByDescending(group => group.Max(item => item.File.TotalSize));
            await Parallel.ForEachAsync(destinations, new ParallelOptions { MaxDegreeOfParallelism = 8, CancellationToken = ct },
                async (destination, token) =>
            {
                foreach (var item in destination)
                    await DownloadFileAsync(destination.Key, item.Id, item.Key, item.File, token);
            });

            async Task DownloadFileAsync(string file, uint depot, byte[] key, DepotManifest.FileData entry, CancellationToken token)
            {
                token.ThrowIfCancellationRequested();
                var relative = StoreFiles.ContentPath(entry.FileName);
                if (installedContent != null && relative != null && await StoreFiles.TryReuseContentAsync(
                    installedContent, relative, file, entry.TotalSize, entry.FileHash, token))
                {
                    Report(entry.TotalSize, true);
                    return;
                }
                await using (var output = File.Create(file))
                {
                    output.SetLength(checked((long)entry.TotalSize));
                    foreach (var chunk in entry.Chunks.OrderBy(c => c.Offset))
                    {
                        token.ThrowIfCancellationRequested();
                        if (chunk.UncompressedLength > 16 * 1024 * 1024 || chunk.Offset > entry.TotalSize || chunk.UncompressedLength > entry.TotalSize - chunk.Offset)
                            throw new InvalidDataException("A Steam download chunk extends beyond the file.");
                        var bytes = await servers.FetchAsync(depot, async (server, auth) =>
                        {
                            var buffer = new byte[chunk.UncompressedLength];
                            var count = await cdn.DownloadDepotChunkAsync(depot, chunk, server, buffer, key, cdnAuthToken: auth);
                            if (count != buffer.Length) throw new InvalidDataException("A Steam download chunk is incomplete.");
                            return buffer;
                        }, token);
                        output.Position = checked((long)chunk.Offset);
                        await output.WriteAsync(bytes, token);
                        Report((uint)bytes.Length, false);
                    }
                }
                await StoreFiles.VerifySha1Async(file, entry.FileHash, token);
                Report(0, true);
            }
            progress("Steam: Verification complete. Preparing installation…", 90);
            await StoreFiles.PreserveVersionAsync(directory, null, ct);
            return await StoreFiles.PackageAsync(directory, ct);
        }
        finally { Directory.Delete(directory, true); }
    }

    internal static string SafeError(Exception error) => error switch
    {
        AuthenticationException auth => $"Steam authentication failed: {auth.Result}",
        TimeoutException => "Steam timed out. Check your connection and try again.",
        IOException => error.Message,
        _ => "Steam request failed. Check your network, account and Steam Guard, then try again."
    };
}
