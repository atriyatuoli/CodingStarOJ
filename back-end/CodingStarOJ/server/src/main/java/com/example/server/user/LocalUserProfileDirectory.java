package com.example.server.user;

import cn.hutool.core.collection.ListUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.common.exception.BusinessException;
import com.example.common.user.UserProfileDirectory;
import com.example.pojo.dto.UserProfileBatchDTO;
import com.example.pojo.entity.UserEntity;
import com.example.pojo.vo.UserProfileBatchVO;
import com.example.pojo.vo.UserPublicProfileVO;
import com.example.server.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Current in-process user provider; consumers depend on UserProfileDirectory, not UserMapper. */
@Service
@RequiredArgsConstructor
@Slf4j
public class LocalUserProfileDirectory implements UserProfileDirectory {
    private final UserMapper userMapper;

    @Override
    public UserProfileBatchVO findPublicProfiles(Collection<Long> userIds) {
        if (userIds == null || userIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(400, "Invalid user IDs");
        }
        List<Long> requested = userIds.stream().distinct().toList();
        Map<Long, UserPublicProfileVO> profiles = new LinkedHashMap<>();
        try {
            for (List<Long> batch : ListUtil.partition(requested, UserProfileBatchDTO.MAX_USER_IDS)) {
                // Project only permitted fields; credentials and account names never leave the user domain.
                List<UserEntity> users = userMapper.selectList(Wrappers.<UserEntity>lambdaQuery()
                        .select(UserEntity::getId, UserEntity::getNickname).in(UserEntity::getId, batch));
                for (UserEntity user : users) {
                    profiles.put(user.getId(), new UserPublicProfileVO(user.getId(), user.getNickname()));
                }
            }
        } catch (DataAccessException ex) {
            log.warn("Public user profile lookup failed", ex);
            throw new BusinessException(503, "User profiles unavailable");
        }
        return new UserProfileBatchVO(
                requested.stream().filter(profiles::containsKey).map(profiles::get).toList(),
                requested.stream().filter(id -> !profiles.containsKey(id)).toList());
    }
}
