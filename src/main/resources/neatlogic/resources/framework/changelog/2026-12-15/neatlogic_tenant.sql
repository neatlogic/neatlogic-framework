ALTER TABLE `selfcheck_scenario_item` ADD COLUMN `execution_config` mediumtext NULL COMMENT '步骤执行配置';
ALTER TABLE `selfcheck_run_item` ADD COLUMN `execution_config` mediumtext NULL COMMENT '步骤执行配置快照';
ALTER TABLE `selfcheck_run_item` ADD COLUMN `attempts` mediumtext NULL COMMENT '各次尝试摘要';
ALTER TABLE `selfcheck_run_item` ADD COLUMN `output_variables` mediumtext NULL COMMENT '脱敏输出变量';
