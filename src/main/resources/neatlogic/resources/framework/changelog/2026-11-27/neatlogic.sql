ALTER TABLE `server_status`
    MODIFY COLUMN `ip` TEXT NULL COMMENT '应用服务器IPv4地址，多个以逗号分隔';
