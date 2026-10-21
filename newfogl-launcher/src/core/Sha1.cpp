#include "core/Sha1.h"

#include <fstream>
#include <vector>
#include <filesystem>

#include <windows.h>
#include <wincrypt.h>

/**
 * Sha1.cpp - 基于 Windows CryptAPI 的 SHA-1 实现
 *
 * 说明：
 *   · 分块读取文件，避免把大文件整体读进内存
 *   · 句柄在每条路径上都会释放，失败时返回空串
 *
 * @author NewFogL
 * @since 1.0.0
 */
namespace NewFogL {

    namespace {

        /**
         * UTF-8 路径转宽字符
         *
         * @param path UTF-8 编码的路径
         * @return 宽字符路径；失败返回空串
         *
         * 注意事项：
         *   · std::filesystem::path 从窄字符串构造时按系统 ANSI 代码页解释，
         *     中文路径必须先转宽字符，否则 ifstream 会打不开文件
         */
        std::wstring utf8ToWide(const std::string& path) {
            if (path.empty()) return L"";

            const int size = MultiByteToWideChar(
                CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()), nullptr, 0);
            if (size <= 0) return L"";

            std::wstring result(static_cast<size_t>(size), L'\0');
            MultiByteToWideChar(CP_UTF8, 0, path.c_str(), static_cast<int>(path.size()),
                                result.data(), size);
            return result;
        }

        /**
         * UTF-8 路径转 std::filesystem::path
         *
         * @param path UTF-8 编码的路径
         * @return 可安全操作中文路径的对象
         */
        std::filesystem::path toPath(const std::string& path) {
            return std::filesystem::path(utf8ToWide(path));
        }

        /**
         * 把摘要转成小写十六进制
         *
         * @param digest 摘要字节
         * @param length 字节数
         * @return 十六进制字符串
         */
        std::string toHex(const BYTE* digest, DWORD length) {
            static const char* kHex = "0123456789abcdef";
            std::string out;
            out.reserve(length * 2);
            for (DWORD i = 0; i < length; ++i) {
                out += kHex[(digest[i] >> 4) & 0x0F];
                out += kHex[digest[i] & 0x0F];
            }
            return out;
        }

        /**
         * 结束哈希并取摘要
         *
         * @param hash 哈希句柄
         * @return 十六进制摘要；失败返回空串
         */
        std::string finishHash(HCRYPTHASH hash) {
            BYTE digest[20] = {0};
            DWORD length = sizeof(digest);
            if (!CryptGetHashParam(hash, HP_HASHVAL, digest, &length, 0)) {
                return "";
            }
            return toHex(digest, length);
        }

    }

    std::string Sha1::ofBytes(const void* data, std::size_t size) {
        HCRYPTPROV provider = 0;
        HCRYPTHASH hash = 0;

        if (!CryptAcquireContext(&provider, nullptr, nullptr,
                                 PROV_RSA_FULL, CRYPT_VERIFYCONTEXT)) {
            return "";
        }
        if (!CryptCreateHash(provider, CALG_SHA1, 0, 0, &hash)) {
            CryptReleaseContext(provider, 0);
            return "";
        }

        std::string result;
        if (CryptHashData(hash, static_cast<const BYTE*>(data),
                          static_cast<DWORD>(size), 0)) {
            result = finishHash(hash);
        }

        CryptDestroyHash(hash);
        CryptReleaseContext(provider, 0);
        return result;
    }

    std::string Sha1::ofFile(const std::string& path) {
        std::ifstream file(toPath(path), std::ios::binary);
        if (!file.is_open()) return "";

        HCRYPTPROV provider = 0;
        HCRYPTHASH hash = 0;

        if (!CryptAcquireContext(&provider, nullptr, nullptr,
                                 PROV_RSA_FULL, CRYPT_VERIFYCONTEXT)) {
            return "";
        }
        if (!CryptCreateHash(provider, CALG_SHA1, 0, 0, &hash)) {
            CryptReleaseContext(provider, 0);
            return "";
        }

        std::vector<char> buffer(64 * 1024);
        while (file) {
            file.read(buffer.data(), static_cast<std::streamsize>(buffer.size()));
            const std::streamsize read = file.gcount();
            if (read > 0) {
                if (!CryptHashData(hash,
                                   reinterpret_cast<const BYTE*>(buffer.data()),
                                   static_cast<DWORD>(read), 0)) {
                    CryptDestroyHash(hash);
                    CryptReleaseContext(provider, 0);
                    return "";
                }
            }
        }

        std::string result = finishHash(hash);
        CryptDestroyHash(hash);
        CryptReleaseContext(provider, 0);
        return result;
    }

}