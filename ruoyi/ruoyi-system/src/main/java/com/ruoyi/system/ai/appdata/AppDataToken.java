package com.ruoyi.system.ai.appdata;

/**
 * 签发好的应用令牌。
 *
 * @param token                要下发给应用宿主的 JWT(HS256)
 * @param expiresAtEpochSeconds 过期时间(epoch 秒)
 */
public record AppDataToken(String token, long expiresAtEpochSeconds)
{
}
