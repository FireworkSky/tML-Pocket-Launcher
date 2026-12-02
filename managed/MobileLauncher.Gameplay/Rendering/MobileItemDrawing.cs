using System;
using System.Runtime.CompilerServices;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;
using Terraria.UI;

namespace MobileJoystick;

// Item hooks may end the caller's batch to draw with a shader, then start a desktop UI batch.
// Supply the caller's matrix inside the hook and recover its batch and clip before the next draw.
internal readonly struct MobileItemDrawing : IDisposable
{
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
		savedUiMatrix = Main.UIScaleMatrix;
		UiMatrix(null) = transform;
	}

	public void Dispose()
	{
		UiMatrix(null) = savedUiMatrix;
		GraphicsDevice device = batch.GraphicsDevice;
		bool active = Begun(batch);
		if (active && Sort(batch) == sort && Blend(batch) == blend && Sampler(batch) == sampler
			&& Depth(batch) == depth && Rasterizer(batch) == rasterizer && BatchEffect(batch) == effect
			&& Transform(batch) == transform && device.ScissorRectangle == clip && device.Textures[1] == secondaryTexture) return;
		if (active) batch.End();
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
