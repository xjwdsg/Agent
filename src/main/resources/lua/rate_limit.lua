-- KEYS[1]: 限流key
-- ARGV[1]: 最大请求数 (maxRequests)
-- ARGV[2]: 时间窗口大小(秒) (windowSeconds)
-- 返回值: 1-允许, 0-拒绝

local key = KEYS[1]
local max_requests = tonumber(ARGV[1])
local window_seconds = tonumber(ARGV[2])
local now = redis.call('TIME')
local current_time = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)

-- 计算窗口起始时间（毫秒）
local window_start = current_time - (window_seconds * 1000)

-- 1. 移除窗口外的过期请求
redis.call('ZREMRANGEBYSCORE', key, '-inf', window_start)

-- 2. 获取当前窗口内的请求数
local current_count = redis.call('ZCARD', key)

-- 3. 判断是否允许通过
if current_count < max_requests then
    -- 3.1 添加当前请求（使用当前时间戳作为score，member使用时间戳+纳秒保证唯一性）
    local member = current_time .. ':' .. redis.call('INCR', key .. ':seq')
    redis.call('ZADD', key, current_time, member)

    -- 3.2 设置key过期时间（窗口大小 + 1秒缓冲）
    redis.call('EXPIRE', key, window_seconds + 1)

    -- 3.3 删除临时序列号key
    redis.call('DEL', key .. ':seq')

    return 1
else
    return 0
end