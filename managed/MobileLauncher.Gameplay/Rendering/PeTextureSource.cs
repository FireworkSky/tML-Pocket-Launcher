using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using MonoMod.Cil;
using MonoMod.RuntimeDetour;
using ReLogic.Content;
using ReLogic.Content.Sources;
using Terraria;

namespace MobileJoystick;

// AssetSourceController.StaticSource expects exactly one vanilla source, also used by ModContent.HasAsset.
internal sealed class PeTextureSource : XnaDirectContentSource
{
    private const string Extension = ".rawimg";
    private readonly PeTextureCache cache;
    private readonly HashSet<string> overrides;
    internal static PeTextureSource Current { get; private set; }

    internal PeTextureSource(IEnumerable<string> roots, PeTextureCache cache) : this(roots.ToArray(), cache) { }

    private PeTextureSource(string[] roots, PeTextureCache cache) : base(roots)
    {
        this.cache = cache;
        // Desktop ReLogic enumerates only .xnb. Keep its existing registrations
        // and let its OpenStream resolve loose images in the original root order.
        var loose = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (string root in roots)
        {
            string images = Path.Combine(root, "Images");
            if (!Directory.Exists(images)) continue;
            foreach (string path in Directory.EnumerateFiles(images, "*" + Extension, SearchOption.AllDirectories))
            {
                string name = AssetPathHelper.CleanPath(Path.GetRelativePath(root, path)[..^Extension.Length]);
                if (GetExtension(name) == null) loose.Add(name);
            }
        }

        // Normalize known Windows-cased vanilla names (e.g. projectile_179, gore_240, TIles_650)
        // so case-sensitive ReLogic lookups on Android resolve without requiring re-conversion.
        var canonicalPacked = cache.Names.Select(CanonicalAssetName).ToArray();

        // Store only collisions, not a second index of every packed texture.
        overrides = canonicalPacked
            .Where(name => loose.Contains(name) || GetExtension(name) != null)
            .ToHashSet(StringComparer.OrdinalIgnoreCase);
        var packed = canonicalPacked.Where(name => !overrides.Contains(name));
        SetAssetNames(EnumerateAssets().Concat(loose.Concat(packed).Select(name => name + Extension)));
        Current = this;
    }

    private static string CanonicalAssetName(string name)
    {
        if (name.StartsWith("Images/projectile_", StringComparison.Ordinal))
            return "Images/Projectile_" + name["Images/projectile_".Length..];
        if (name.StartsWith("Images/gore_", StringComparison.Ordinal))
            return "Images/Gore_" + name["Images/gore_".Length..];
        if (name.StartsWith("Images/TIles_", StringComparison.Ordinal))
            return "Images/Tiles_" + name["Images/TIles_".Length..];
        return name;
    }

    internal static void Install(string directory, List<IDisposable> hooks)
    {
        var cache = new PeTextureCache(directory);
        hooks.Add(cache);
        var load = typeof(Main).GetMethod("LoadContent", BindingFlags.Instance | BindingFlags.NonPublic)
            ?? throw new MissingMethodException(typeof(Main).FullName, "LoadContent");
        hooks.Add(new ILHook(load, il =>
        {
            var cursor = new ILCursor(il);
            if (!cursor.TryGotoNext(i => i.MatchNewobj<XnaDirectContentSource>()))
                throw new InvalidOperationException("Cannot locate the vanilla texture source in Main.LoadContent.");
            cursor.Remove();
            cursor.EmitDelegate<Func<IEnumerable<string>, XnaDirectContentSource>>(roots => new PeTextureSource(roots, cache));
        }));
    }

    internal int GetRawLength(string logicalPath)
    {
        string name = AssetPathHelper.CleanPath(logicalPath);
        return overrides.Contains(name) ? 0 : cache.GetRawLength(name);
    }

    public override Stream OpenStream(string assetName)
    {
        if (assetName.EndsWith(Extension, StringComparison.Ordinal))
        {
            string name = AssetPathHelper.CleanPath(assetName[..^Extension.Length]);
            if (!overrides.Contains(name) && cache.GetRawLength(name) > 0)
            {
                var stream = cache.Open(name);
                PeTextureWarmup.Record(name);
                return stream;
            }
        }
        return base.OpenStream(assetName);
    }
}
