using System;
using System.Runtime.CompilerServices;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.UI;

namespace MobileJoystick;

// Item hooks may end the caller's batch to draw with a shader, then start a desktop UI batch.
// Supply the caller's matrix inside the hook and recover its batch and clip before the next draw.
internal readonly struct MobileItemDrawing : IDisposable
{
	private readonly record struct Pass(SpriteBatch Batch, Matrix Transform, Matrix Desktop, RasterizerState Rasterizer,
		Rectangle Clip, RenderTargetBinding Target, int TargetCount);
	[ThreadStatic] private static Pass current;
	[ThreadStatic] private static RenderTargetBinding[] targetBuffer;
	private readonly Pass previous;
	private readonly SpriteBatch batch;
	private readonly Matrix savedUiMatrix, transform;
	private readonly SpriteSortMode sort;
	private readonly BlendState blend;
	private readonly SamplerState sampler;
	private readonly DepthStencilState depth;
	private readonly RasterizerState rasterizer;
	private readonly Effect effect;
	private readonly Rectangle clip;
	private readonly Texture secondaryTexture;
	private readonly float inventoryScale;
	private readonly Viewport viewport;

	private delegate void Begin(SpriteBatch batch, SpriteSortMode sort, BlendState blend, SamplerState sampler,
		DepthStencilState depth, RasterizerState rasterizer, Effect effect, Matrix transform);

	internal static IDisposable HookBatchBegin()
	{
		var method = typeof(SpriteBatch).GetMethod(nameof(SpriteBatch.Begin), new[] { typeof(SpriteSortMode),
			typeof(BlendState), typeof(SamplerState), typeof(DepthStencilState), typeof(RasterizerState), typeof(Effect), typeof(Matrix) });
		return new Hook(method, (Action<Begin, SpriteBatch, SpriteSortMode, BlendState, SamplerState,
			DepthStencilState, RasterizerState, Effect, Matrix>)BeginItemPass);
	}

	private static RenderTargetBinding Target(GraphicsDevice device, int count)
	{
		if (count != 1) return default;
		targetBuffer ??= new RenderTargetBinding[1];
		device.GetRenderTargetsNoAllocEXT(targetBuffer);
		var target = targetBuffer[0];
		targetBuffer[0] = default;
		return target;
	}

	private static void BeginItemPass(Begin next, SpriteBatch batch, SpriteSortMode sort, BlendState blend,
		SamplerState sampler, DepthStencilState depth, RasterizerState rasterizer, Effect effect, Matrix transform)
	{
		if (current.Batch == batch && current.TargetCount <= 1) {
			var device = batch.GraphicsDevice;
			int count = device.GetRenderTargetsNoAllocEXT(null);
			var target = Target(device, count);
			if (count == current.TargetCount && target.RenderTarget == current.Target.RenderTarget
				&& target.CubeMapFace == current.Target.CubeMapFace) {
				if (transform == current.Desktop || transform == Matrix.Identity) transform = current.Transform;
				if (current.Rasterizer.ScissorTestEnable) {
					if (rasterizer?.ScissorTestEnable != true) rasterizer = current.Rasterizer;
					var clip = Rectangle.Intersect(current.Clip, device.ScissorRectangle);
					if (device.ScissorRectangle != clip) device.ScissorRectangle = clip;
				}
			}
		}
		next(batch, sort, blend, sampler, depth, rasterizer, effect, transform);
	}

	internal MobileItemDrawing(SpriteBatch batch)
	{
		this.batch = batch;
		transform = Transform(batch);
		sort = Sort(batch);
		blend = Blend(batch);
		sampler = Sampler(batch);
		depth = Depth(batch);
		rasterizer = Rasterizer(batch);
		effect = BatchEffect(batch);
		clip = batch.GraphicsDevice.ScissorRectangle;
		secondaryTexture = batch.GraphicsDevice.Textures[1];
		viewport = batch.GraphicsDevice.Viewport;
		inventoryScale = Main.inventoryScale;
		savedUiMatrix = Main.UIScaleMatrix;
		previous = current;
		int count = batch.GraphicsDevice.GetRenderTargetsNoAllocEXT(null);
		current = new Pass(batch, transform, previous.Batch == batch ? previous.Desktop : savedUiMatrix,
			rasterizer, clip, Target(batch.GraphicsDevice, count), count);
		UiMatrix(null) = transform;
	}

	public void Dispose()
	{
		current = previous;
		UiMatrix(null) = savedUiMatrix;
		Main.inventoryScale = inventoryScale;
		GraphicsDevice device = batch.GraphicsDevice;
		var activeViewport = device.Viewport;
		bool sameViewport = activeViewport.Bounds == viewport.Bounds && activeViewport.MinDepth == viewport.MinDepth
			&& activeViewport.MaxDepth == viewport.MaxDepth;
		bool active = Begun(batch);
		if (active && Sort(batch) == sort && Blend(batch) == blend && Sampler(batch) == sampler
			&& Depth(batch) == depth && Rasterizer(batch) == rasterizer && BatchEffect(batch) == effect
			&& Transform(batch) == transform && sameViewport && device.ScissorRectangle == clip && device.Textures[1] == secondaryTexture) return;
		if (active) batch.End();
		if (!sameViewport) device.Viewport = viewport;
		device.ScissorRectangle = clip;
		device.Textures[1] = secondaryTexture;
		batch.Begin(sort, blend, sampler, depth, rasterizer, effect, transform);
	}

	internal static void DrawSlot(SpriteBatch batch, ref Item item, int context, Vector2 position, Color color = default)
	{
		using var state = new MobileItemDrawing(batch);
		ItemSlot.Draw(batch, ref item, context, position, color);
	}

	internal static void DrawIcon(Item item, int context, SpriteBatch batch, Vector2 center, float scale, float limit, Color color)
	{
		using var state = new MobileItemDrawing(batch);
		ItemSlot.DrawItemIcon(item, context, batch, center, scale, limit, color);
	}

	[UnsafeAccessor(UnsafeAccessorKind.StaticField, Name = "_uiScaleMatrix")]
	private static extern ref Matrix UiMatrix(Main unused);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "beginCalled")]
	private static extern ref bool Begun(SpriteBatch batch);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "sortMode")]
	private static extern ref SpriteSortMode Sort(SpriteBatch batch);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "blendState")]
	private static extern ref BlendState Blend(SpriteBatch batch);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "samplerState")]
	private static extern ref SamplerState Sampler(SpriteBatch batch);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "depthStencilState")]
	private static extern ref DepthStencilState Depth(SpriteBatch batch);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "rasterizerState")]
	private static extern ref RasterizerState Rasterizer(SpriteBatch batch);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "customEffect")]
	private static extern ref Effect BatchEffect(SpriteBatch batch);
	[UnsafeAccessor(UnsafeAccessorKind.Field, Name = "transformMatrix")]
	private static extern ref Matrix Transform(SpriteBatch batch);
}
