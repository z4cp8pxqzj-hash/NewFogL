#include "auth/TokenCrypto.h"

#include <QByteArray>

#include <windows.h>
#include <wincrypt.h>

/**
 * TokenCrypto.cpp - DPAPI 加解密实现
 *
 * 说明：
 *   · 密文格式固定为 dpapi:<Base64>，前缀用于区分旧版明文
 *   · 作用域为当前 Windows 用户，换用户或换机器无法解密，属于预期行为
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {
        constexpr const char* kPrefix = "dpapi:";

        // 固定附加熵：提高同机其他进程直接解密的门槛
        constexpr const char* kEntropyText = "NewFogL.Token.v1";

        /**
         * 构造 DPAPI 附加熵
         *
         * @return 指向固定熵的 DATA_BLOB
         */
        DATA_BLOB entropyBlob() {
            DATA_BLOB blob{};
            blob.pbData = reinterpret_cast<BYTE*>(
                const_cast<char*>(kEntropyText));
            blob.cbData = static_cast<DWORD>(std::char_traits<char>::length(kEntropyText));
            return blob;
        }
    }

    std::string TokenCrypto::protect(const std::string& plain) {
        if (plain.empty()) return "";

        DATA_BLOB in{};
        in.pbData = reinterpret_cast<BYTE*>(const_cast<char*>(plain.data()));
        in.cbData = static_cast<DWORD>(plain.size());

        DATA_BLOB entropy = entropyBlob();
        DATA_BLOB out{};
        if (!CryptProtectData(&in, L"NewFogL token", &entropy, nullptr,
                              nullptr, 0, &out)) {
            return "";
        }

        QByteArray blob(reinterpret_cast<const char*>(out.pbData),
                        static_cast<int>(out.cbData));
        LocalFree(out.pbData);

        return std::string(kPrefix) + blob.toBase64().toStdString();
    }

    std::string TokenCrypto::unprotect(const std::string& stored) {
        if (stored.empty()) return "";
        // 只接受 DPAPI 密文；非 dpapi: 前缀一律视为无效，
        // 避免配置文件被篡改成明文后绕过加密直接使用
        if (!isProtected(stored)) return "";

        QByteArray blob = QByteArray::fromBase64(
            QByteArray::fromStdString(stored.substr(std::string(kPrefix).size())));

        DATA_BLOB in{};
        in.pbData = reinterpret_cast<BYTE*>(blob.data());
        in.cbData = static_cast<DWORD>(blob.size());

        DATA_BLOB entropy = entropyBlob();
        DATA_BLOB out{};

        // 先按新格式带熵解密；失败再按旧格式尝试一次，兼容历史密文
        if (!CryptUnprotectData(&in, nullptr, &entropy, nullptr,
                                nullptr, 0, &out)) {
            if (!CryptUnprotectData(&in, nullptr, nullptr, nullptr,
                                    nullptr, 0, &out)) {
                return "";
            }
        }

        std::string plain(reinterpret_cast<const char*>(out.pbData), out.cbData);
        LocalFree(out.pbData);
        return plain;
    }

    bool TokenCrypto::isProtected(const std::string& stored) {
        return stored.rfind(kPrefix, 0) == 0;
    }

}