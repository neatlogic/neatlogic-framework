CREATE TABLE IF NOT EXISTS `mq_subscribe_node` (
    `server_id`   int          NOT NULL COMMENT '服务节点ID',
    `is_excluded` tinyint      NOT NULL DEFAULT 0 COMMENT '是否排除订阅',
    `revision`    bigint       NOT NULL DEFAULT 0 COMMENT '配置版本',
    `lcu`         char(32)     NOT NULL COMMENT '修改人',
    `lcd`         timestamp(3) NOT NULL COMMENT '修改时间',
    PRIMARY KEY (`server_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT = 'MQ订阅节点配置';

CREATE TABLE IF NOT EXISTS `mq_subscribe_node_diagnostic` (
    `server_id`       int           NOT NULL COMMENT '服务节点ID',
    `subscribe_id`    bigint        NOT NULL COMMENT '订阅ID',
    `subscribe_name`  varchar(50)   NOT NULL COMMENT '失败时的订阅标识',
    `topic_name`      varchar(50)   NULL DEFAULT NULL COMMENT '失败时的主题',
    `handler`         varchar(50)   NOT NULL COMMENT '失败时的MQ类型',
    `stage`           varchar(16)   NOT NULL COMMENT '失败阶段',
    `exception_type`  varchar(255)  NOT NULL COMMENT '异常类型',
    `reason`          varchar(512)  NOT NULL COMMENT '脱敏后的失败原因',
    `first_failed_at` timestamp(3)  NOT NULL COMMENT '本轮首次失败时间',
    `last_failed_at`  timestamp(3)  NOT NULL COMMENT '最近失败时间',
    `recovered_at`    timestamp(3)  NULL DEFAULT NULL COMMENT '最近恢复时间',
    PRIMARY KEY (`server_id`, `subscribe_id`),
    KEY `idx_subscribe_id` (`subscribe_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT = 'MQ订阅节点故障诊断';
