-- 11 位电话号码的 RC4 密文包含前缀共 27 字符，先扩容再启用加密保存及历史迁移。
ALTER TABLE `user` MODIFY COLUMN `phone` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NULL DEFAULT NULL COMMENT '电话（RC4加密存储）';
