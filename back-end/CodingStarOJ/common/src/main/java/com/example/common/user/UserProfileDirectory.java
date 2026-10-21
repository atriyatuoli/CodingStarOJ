package com.example.common.user;

import com.example.pojo.vo.UserProfileBatchVO;

import java.util.Collection;

/**
 * User-owned display facts, independent of persistence or transport. Implementations return
 * every distinct requested ID in profiles or missingUserIds, or fail the entire lookup with
 * BusinessException(503). They must not turn a dependency failure into missing users.
 * These facts carry no authorization decision; use the authenticated identity for permissions.
 */
public interface UserProfileDirectory {
    UserProfileBatchVO findPublicProfiles(Collection<Long> userIds);
}
