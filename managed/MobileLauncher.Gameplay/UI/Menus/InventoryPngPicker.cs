using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading.Tasks;

namespace MobileJoystick;

internal static class InventoryPngPicker
{
	[UnmanagedFunctionPointer(CallingConvention.Cdecl)]
	private delegate void FileCallback(IntPtr user, IntPtr files, int filter);
	private static readonly FileCallback callback = OnSelected;

	[DllImport("SDL3", CallingConvention = CallingConvention.Cdecl)]
	private static extern void SDL_ShowOpenFileDialog(FileCallback callback, IntPtr user, IntPtr window,
		IntPtr filters, int count, IntPtr directory, byte multiple);
	[DllImport("SDL3")] private static extern IntPtr SDL_IOFromFile([MarshalAs(UnmanagedType.LPUTF8Str)] string path, string mode);
	[DllImport("SDL3")] private static extern nuint SDL_ReadIO(IntPtr stream, [Out] byte[] bytes, nuint size);
	[DllImport("SDL3")] private static extern int SDL_GetIOStatus(IntPtr stream);
	[DllImport("SDL3")] private static extern byte SDL_CloseIO(IntPtr stream);

	internal static async Task<string> Pick()
	{
		var completion = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
		var handle = GCHandle.Alloc(completion);
		// SDL retains the filter name and pattern until the Android chooser returns.
		IntPtr name = Marshal.StringToCoTaskMemUTF8("PNG"), pattern = Marshal.StringToCoTaskMemUTF8("png");
		IntPtr filters = Marshal.AllocHGlobal(IntPtr.Size * 2);
		string path;
		try {
			Marshal.WriteIntPtr(filters, name);
			Marshal.WriteIntPtr(filters, IntPtr.Size, pattern);
			SDL_ShowOpenFileDialog(callback, GCHandle.ToIntPtr(handle), IntPtr.Zero, filters, 1, IntPtr.Zero, 0);
			path = await completion.Task.ConfigureAwait(false);
		}
		finally {
			handle.Free();
			Marshal.FreeCoTaskMem(name);
			Marshal.FreeCoTaskMem(pattern);
			Marshal.FreeHGlobal(filters);
		}
		return path == null ? null : await Task.Run(() => ReadPng(path)).ConfigureAwait(false);
	}

	private static void OnSelected(IntPtr user, IntPtr files, int filter)
	{
		var completion = (TaskCompletionSource<string>)GCHandle.FromIntPtr(user).Target;
		if (files == IntPtr.Zero) completion.TrySetException(new IOException("Could not open the Android file picker."));
		else completion.TrySetResult(Marshal.PtrToStringUTF8(Marshal.ReadIntPtr(files)));
	}

	private static string ReadPng(string path)
	{
		IntPtr stream = SDL_IOFromFile(path, "rb");
		if (stream == IntPtr.Zero) throw new IOException("Cannot read the selected document.");
		try {
			using var output = new MemoryStream();
			var buffer = new byte[8192];
			int count;
			while ((count = (int)SDL_ReadIO(stream, buffer, (nuint)buffer.Length)) > 0) {
				if (output.Length + count > 128 * 1024) throw new InvalidDataException("PNG exceeds 128 KiB.");
				output.Write(buffer, 0, count);
			}
			if (SDL_GetIOStatus(stream) != 2) throw new IOException("Incomplete document read.");
			return "data:image/png;base64," + Convert.ToBase64String(output.ToArray());
		}
		finally { SDL_CloseIO(stream); }
	}
}
