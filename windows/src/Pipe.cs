using System;
using System.IO;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Threading;

namespace PasteBounce
{
    /// <summary>
    /// How a second launch (Send to, or opening the app again) reaches the copy that is already running.
    /// Only the same Windows user on the same PC can open it.
    /// </summary>
    internal static class Pipe
    {
        private static string Name { get { return App.Instance + "-" + WindowsIdentity.GetCurrent().User.Value; } }

        /// <summary>Blocks on its own thread until somebody writes, so it uses no CPU while idle.</summary>
        public static void Listen(Func<string[], string> handle)
        {
            new Thread(() =>
            {
                while (true)
                {
                    try
                    {
                        var security = new PipeSecurity();
                        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.NetworkSid, null), PipeAccessRights.FullControl, AccessControlType.Deny));
                        security.AddAccessRule(new PipeAccessRule(WindowsIdentity.GetCurrent().User, PipeAccessRights.FullControl, AccessControlType.Allow));
                        using (var pipe = new NamedPipeServerStream(Name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.None, 4096, 4096, security))
                        {
                            pipe.WaitForConnection();
                            var reader = new BinaryReader(pipe);
                            var words = new string[Math.Min(reader.ReadInt32(), 10000)];
                            for (int i = 0; i < words.Length; i++) words[i] = reader.ReadString();
                            var writer = new BinaryWriter(pipe);
                            writer.Write(handle(words) ?? "");
                            writer.Flush();
                            try { pipe.WaitForPipeDrain(); }
                            catch (IOException) { } // It has read the answer and is already gone.
                        }
                    }
                    catch (Exception e)
                    {
                        Log.Write("Second launch: " + e.Message);
                        Thread.Sleep(1000);
                    }
                }
            })
            { IsBackground = true, Name = "pipe" }.Start();
        }

        /// <summary>Returns the answer: empty when it worked, or what went wrong.</summary>
        public static string Send(params string[] words)
        {
            using (var pipe = new NamedPipeClientStream(".", Name, PipeDirection.InOut))
            {
                pipe.Connect(5000);
                var writer = new BinaryWriter(pipe);
                writer.Write(words.Length);
                foreach (string word in words) writer.Write(word);
                writer.Flush();
                return new BinaryReader(pipe).ReadString();
            }
        }
    }
}
