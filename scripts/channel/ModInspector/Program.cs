using System.Reflection.Metadata;
using System.Reflection.PortableExecutable;
using System.Text.Json;
using ICSharpCode.Decompiler;
using ICSharpCode.Decompiler.CSharp;
using MobileLauncher.Stores;
using SteamKit2;
using SteamKit2.Discovery;

try
{
    if (args is ["download", var item, var directory])
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromMinutes(3));
        using var connection = await ConnectAnonymous(timeout.Token);
        const uint app = 1281930;
        var client = connection.Client;
        if (!ulong.TryParse(item, out var id))
        {
            var match = await WorkshopService.FindModAsync(client, item, timeout.Token);
            if (match == null) { Console.WriteLine("null"); return 0; }
            id = match.publishedfileid;
        }
        var result = await WorkshopService.DownloadAsync(client, app, id, directory, (_, _) => { }, timeout.Token);
        Console.WriteLine(result.ToJsonString());
        return 0;
    }
    if (args is not ["method", var assembly, var frame]) return 2;
    using var stream = File.OpenRead(assembly);
    using var pe = new PEReader(stream);
    var metadata = pe.GetMetadataReader();
    var matches = new List<MethodDefinitionHandle>();
    foreach (var handle in metadata.TypeDefinitions)
    {
        var type = metadata.GetTypeDefinition(handle);
        var typeName = metadata.GetString(type.Name);
        var ns = metadata.GetString(type.Namespace);
        var prefix = (ns.Length == 0 ? "" : ns + ".") + typeName + ".";
        if (!frame.StartsWith(prefix, StringComparison.Ordinal)) continue;
        foreach (var method in type.GetMethods())
            if (metadata.GetString(metadata.GetMethodDefinition(method).Name) == frame[prefix.Length..])
                matches.Add(method);
    }
    if (matches.Count != 1) { Console.WriteLine("null"); return 0; }
    var decompiler = new CSharpDecompiler(assembly, new DecompilerSettings { ThrowOnAssemblyResolveErrors = false });
    var code = decompiler.DecompileAsString(matches[0]);
    Console.WriteLine(JsonSerializer.Serialize(new { frame, code = code[..Math.Min(4200, code.Length)] }));
    return 0;
}
catch (Exception error)
{
    Console.Error.WriteLine($"Inspection failed ({error.GetType().Name})");
    return 1;
}

static async Task<SteamConnection> ConnectAnonymous(CancellationToken ct)
{
    SteamRoute[] routes = [new(ProtocolTypes.WebSocket, true), new(ProtocolTypes.WebSocket), new(ProtocolTypes.WebSocket, true), new(ProtocolTypes.Tcp, true)];
    for (var i = 0; i < routes.Length; i++)
    {
        var connection = new SteamConnection(routes[i]);
        try
        {
            if (i == 0)
            {
                using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(8) };
                const string directory = "https://api.steamchina.com/ISteamDirectory/GetCMListForConnect/v1/?cellid=0&cmtype=websockets&maxcount=80";
                using var json = JsonDocument.Parse(await http.GetByteArrayAsync(directory, ct));
                var servers = json.RootElement.GetProperty("response").GetProperty("serverlist").EnumerateArray()
                    .Select(s => s.GetProperty("endpoint").GetString() ?? "")
                    .Where(s => Uri.TryCreate("wss://" + s, UriKind.Absolute, out var uri) &&
                        uri.Host.EndsWith(".steamchina.com", StringComparison.OrdinalIgnoreCase))
                    .OrderByDescending(s => s.EndsWith(":443", StringComparison.Ordinal))
                    .Select(ServerRecord.CreateWebSocketServer).ToArray();
                if (servers.Length == 0) throw new IOException("No regional Steam servers");
                connection.Client.Servers.ReplaceList(servers);
            }
            await connection.ConnectAsync(ct);
            await connection.LogOnAnonymousAsync(ct);
            return connection;
        }
        catch (Exception) when (!ct.IsCancellationRequested)
        {
            connection.Dispose();
        }
    }
    throw new IOException("Steam anonymous connection unavailable");
}
