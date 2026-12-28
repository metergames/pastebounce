using System;
using System.IO;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace PasteBounce
{
    /// <summary>
    /// The PC's own certificate. It is made once, on this PC. The private key lives in the Windows key store of the
    /// current user and can't be exported, so there is no secret in any of the app's files.
    /// </summary>
    internal static class Identity
    {
        private const string FileName = "identity.cer";

        public static X509Certificate2 LoadOrCreate(Settings settings)
        {
            string file = Path.Combine(settings.Dir, FileName);
            if (settings.KeyName != "" && File.Exists(file))
            {
                try
                {
                    using (var bare = new X509Certificate2(file))
                    using (CngKey key = CngKey.Open(settings.KeyName))
                    using (var ecdsa = new ECDsaCng(key))
                        return bare.CopyWithPrivateKey(ecdsa);
                }
                catch (CryptographicException e) { Log.Write("The certificate couldn't be used, so a new one is made: " + e.Message); }
            }
            return Create(settings, file);
        }

        private static X509Certificate2 Create(Settings settings, string file)
        {
            Delete(settings);
            string name = "PasteBounce-" + Guid.NewGuid().ToString("N");
            var rules = new CngKeyCreationParameters { ExportPolicy = CngExportPolicies.None, KeyUsage = CngKeyUsages.Signing };
            using (CngKey key = CngKey.Create(CngAlgorithm.ECDsaP256, name, rules))
            using (var ecdsa = new ECDsaCng(key))
            {
                var request = new CertificateRequest("CN=PasteBounce", ecdsa, HashAlgorithmName.SHA256);
                DateTimeOffset now = DateTimeOffset.UtcNow;
                // Phones recognise the certificate through the pairing code, so there is nothing to renew.
                X509Certificate2 certificate = request.CreateSelfSigned(now.AddDays(-2), now.AddYears(50));
                File.WriteAllBytes(file, certificate.RawData);
                settings.KeyName = name;
                settings.Save();
                return certificate;
            }
        }

        /// <summary>Removes the private key from the Windows key store.</summary>
        public static void Delete(Settings settings)
        {
            if (settings.KeyName == "") return;
            try
            {
                if (CngKey.Exists(settings.KeyName))
                    using (CngKey key = CngKey.Open(settings.KeyName)) key.Delete();
            }
            catch (CryptographicException e) { Log.Write("The old key couldn't be removed: " + e.Message); }
            settings.KeyName = "";
        }
    }
}
