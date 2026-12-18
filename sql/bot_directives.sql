SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- ----------------------------
-- Table structure for bot_directives
-- ----------------------------
DROP TABLE IF EXISTS `bot_directives`;
CREATE TABLE `bot_directives`  (
  `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '主键',
  `category_id` bigint(20) NULL DEFAULT NULL COMMENT '分类Id',
  `directive_name` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NULL DEFAULT NULL COMMENT '指令名称',
  `description` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NULL DEFAULT NULL COMMENT '显示描述',
  `detail` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NULL DEFAULT NULL COMMENT '具体描述',
  `regex` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NULL DEFAULT NULL COMMENT '指令校验正则',
  `enable` tinyint(1) NULL DEFAULT 1 COMMENT '是否启用  0为否 1为是',
  `del_status` tinyint(1) NULL DEFAULT 0 COMMENT '是否删除  0为否 1为是',
  `create_time` datetime NULL DEFAULT NULL COMMENT '创建时间',
  `update_time` datetime NULL DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_general_ci ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of bot_directives
-- ----------------------------
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '帮助/菜单/help', '帮助信息', '获取帮助信息', '\\b(帮助|菜单|help)\\b', 0, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '天气 城市', '查询城市的天气', '如使用「天气 北京」来查询北京当前的天气情况', '\\b^天气\\s(\\S+)', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '地理 城市', '查询城市的地理信息', '如使用「地理 北京」来查询北京的地理信息', '\\b^地理\\s(\\S+)', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '清除缓存', '清除机器人的缓存', '使用指令清除机器人的一些缓存内容', '\\b清除缓存\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '更新资源', '更新机器人用到的资源', '更新机器人用到的资源，可以保持机器人的功能为最新', '\\b更新资源\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '无量姬状态', '获取无量姬的运行状态', '获取无量姬在当前系统中的运行状态', '\\b无量姬状态\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '重载指令', '重新加载指令列表', '重新加载指令列表，刷新可用指令', '\\b重载指令\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (1, '日活', '查看无量姬当前的日活~', '查看无量姬当前的日活~', '\\b(日活)\\b', 0, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '更新词库', '同步Warframe市场目录', '同步Market物品、武器目录及紫卡属性中文', '\\b更新词库\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, 'wm', 'wm市场物品查询', '使用指令「wm 物品名」来查询Warframe Market上的物品订单\n如「wm 毒妈一套」，支持中文模糊查询', CONCAT('(?i)', CHAR(92 USING utf8mb4), 'bwm(?!价格(?:查询)?$)', CHAR(92 USING utf8mb4), 's*(', CHAR(92 USING utf8mb4), 'S+.*)$'), 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '部件', '查询部件截图的市场价格', '引用或直接发送最多两张部件售卖截图，也可先发送「部件」再于1分钟内补图。', '(?i)^(部件|WM价格|WM价格查询)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, 'wr', 'wm市场紫卡查询', '使用指令「wr 物品名 词条」来查询Warframe Market上的紫卡订单\n如「wr 战刃 暴击 无负」，支持中文模糊查询', '(?i)\\b(wr|wmr)\\s*(\\S+.*)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '紫卡分析', '分析紫卡图片或文字词条', '发送「紫卡分析」和一张紫卡图片；或先发送指令，再于1分钟内发送图片。图片可用「紫卡分析 等级8」指定等级。文字示例：紫卡分析 -文字 绝路/+220.9% 伤害/+108.6% 触发几率', CONCAT(
        '^紫卡分析(?:', CHAR(92 USING utf8mb4),
        's+(?:等级', CHAR(92 USING utf8mb4),
        's*)?([0-8])|', CHAR(92 USING utf8mb4),
        's+-文字(?:', CHAR(92 USING utf8mb4),
        's+[', CHAR(92 USING utf8mb4),
        's', CHAR(92 USING utf8mb4), 'S]*)?)?$'
    ), 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, 'wl', 'wm市场玄骸查询', '使用指令「wl 物品名 有无幻纹 属性 伤害数值等」来查询Warframe Market上的玄骸订单\n如「wl 信条·冷冻光束步枪 火 无 60」，支持中文模糊查询', '(?i)\\bwl\\s*(\\S+.*)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '裂缝', '裂缝信息', '获取 Warframe 普通裂缝的信息', '\\b(裂缝|裂隙)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '钢铁裂缝', '钢铁裂缝信息', '获取 Warframe 钢铁裂缝的信息', '\\b(钢铁裂缝|钢铁裂隙)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '九重天', '九重天裂缝信息', '获取 Warframe 九重天裂缝信息', '\\b九重天\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '奸商', '虚空商人信息', '获取 Warframe 虚空商人信息', '\\b奸商\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '钢铁', '钢铁之路信息', '获取 Warframe 钢铁之路信息', '\\b钢铁\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '警报', '查看当前警报', '查看正在进行的警报任务、节点、奖励和剩余时间。', '^警报$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '突击', '查看每日突击', '获取 Warframe 每日突击信息', '\\b突击\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '仲裁', '查看当前及后续仲裁任务', '使用「仲裁」查看仲裁任务；使用「仲裁 帮助」查看用法。', '^仲裁(?!表|分析|日志).*$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '仲裁表', '查看仲裁排期与评级', '默认显示全部评级，每页15条，使用 -页码 翻页；支持高价值、S、A+、A、A-、B、C、未分级筛选。例：仲裁表；仲裁表 高价值 -2；仲裁表 A+ -2。使用「仲裁表 帮助」查看用法。', '^仲裁表(.*)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '仲裁分析', '分析EE.log中的仲裁对局', '直接发送主机的EE.log，或先发「仲裁分析」，5分钟内发送文件。使用「仲裁分析 上次 详情」查询自己上次仲裁详细情况。使用「我的仲裁」查看固定编号，再发「仲裁分析 #35」或「仲裁分析 #35 详情」查看该局，可组合加成参数，不能与「上次」「第x局」或新文件同时使用。可用参数「详情/第x局/无掉率/无数量/无祝福/无巡回/无加成」', CONCAT('^仲裁(?:分析|日志)(?:', CHAR(92 USING utf8mb4), 's+(.*))?$'), 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '执刑官', '查看每周突击信息', '获取 Warframe 每周突击信息', '\\b(执(?:行|刑)官)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '电波', '查看午夜电波信息', '查询 Warframe 午夜电波信息', '\\b(电波|午夜电波)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '火卫二状态', '查看火卫二平原状态', '查询 Warframe 火卫二平原当前状态\n可以使用的指令有 火卫二状态|火星状态|火星平原状态|火卫二平原状态|火卫二平原|火星平原', '\\b(火卫二状态|火星状态|火星平原状态|火卫二平原状态|火卫二平原|火星平原)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '希图斯状态', '查看希图斯平原状态', '查询 Warframe 地球平原当前状态\n可以使用指令 地球状态|地球平原状态|希图斯状态|夜灵平原状态 进行查询', '\\b(地球平原状态|希图斯状态|夜灵平原状态|地球平原|夜灵平原)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '地球状态', '查看地球昼夜循环状态', '查询 Warframe 地球昼夜循环当前状态\n可以使用指令 地球状态|地球平原状态|希图斯状态|夜灵平原状态 进行查询', '\\b(地球状态|地球时间|地球)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '金星状态', '查看金星平原状态', '查询 Warframe 金星平原当前状态\n可以使用指令 金星状态|金星平原状态|福尔图娜状态|福尔图娜平原状态|金星平原|福尔图娜 进行查询', '\\b(金星状态|金星平原状态|福尔图娜状态|福尔图娜平原状态|金星平原|福尔图娜)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '双衍状态', '查看双衍平原当前状态', '查询 Warframe 双衍平原状态 可以使用指令 双衍|双衍平原|双衍状态|双衍平原状态|回廊状态|虚空平原状态|复眠螺旋|复眠螺旋状态|王境状态 进行查询', '\\b(双衍|双衍平原|双衍状态|双衍平原状态|回廊状态|虚空平原状态|复眠螺旋|复眠螺旋状态|王境状态)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '平原', '查看全部平原的状态信息', '查询 Warframe 所有平原当前状态\n可以使用指令 平原|全部平原|平原时间 进行查询', '\\b(平原|全部平原|平原时间)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '入侵', '查询当前的入侵信息', '查询 Warframe 当前的入侵信息', '\\b入侵\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '本周灵化', '查看本周回廊的灵化信息', '查询 Warframe 本周回廊信息\n可以使用指令 本周灵化|这周灵化|灵化|回廊|钢铁回廊|本周回廊 进行查询', '\\b(本周灵化|这周灵化|灵化|回廊|钢铁回廊|本周回廊)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '紫卡排行', '查看紫卡价格排行榜', '查询 DE官方公布的 Warframe 的紫卡成交价格排行榜\n可以使用指令 「紫卡价格|紫卡排行|紫卡」进行查询', '\\b(紫卡价格|紫卡排行|紫卡|紫卡均价)(\\s+.*)?$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '增幅器', '查看增幅器部件', '查询 Warframe 增幅器序号与功能\n可以使用指令 增幅器|指挥官|指挥官武器|amp 进行查询', '(?i)\\b(增幅器|指挥官|指挥官武器|amp)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '希图斯幽魂', '查看幽魂快速获取路线', '查看 Warframe 在希图斯平原快速获取幽魂的路线\n可以使用指令 幽魂|希图斯幽魂 进行查询', '(?i)\\b(幽魂|希图斯幽魂)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '金星地图', '查看金星平原地图', '发送「金星地图」查看 Warframe 金星平原地图。', '^金星地图$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '融合词条', '查看紫卡融合词条参考图', '发送「融合词条」查看 Warframe 紫卡融合词条参考图。', '^融合词条$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '订阅', '订阅世界状态通知', '用法：订阅 玩法 条件。发送「订阅」查看支持的玩法，发送「订阅 玩法」查看可用功能。例：订阅 钢铁裂缝 海王星 防御。', CONCAT('^订阅(?:', CHAR(92 USING utf8mb4), 's+([', CHAR(92 USING utf8mb4), 's', CHAR(92 USING utf8mb4), 'S]*))?$'), 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '词条范围', '查看满级紫卡词条数值范围', '用法：词条范围 武器名 [组合]。例：词条范围 布莱顿 2+1。支持2+、2+1、3+、3+1，默认3+1。可按步枪、霰弹枪、手枪、近战、空战枪械、组合枪、自制近战查询。发送「词条范围 帮助」查看用法。', CONCAT('^(?:紫卡)?词条范围(?:', CHAR(92 USING utf8mb4), 's+([', CHAR(92 USING utf8mb4), 's', CHAR(92 USING utf8mb4), 'S]*))?$'), 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '信条/终幕轮换', '查看信条和终幕武器轮换时间', '查看 Warframe 在佩兰数列购买的武器和终幕武器的轮换时间\n可以使用指令 信条|终幕|终幕轮换|信条轮换 进行查询', '(?i)\\b(信条|终幕|终幕轮换|信条轮换)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (3, '重开', '开始人生重开游戏', '人生没有彩排，只有重开\n人生重开模拟器启动指令，使用「重开」来进行游戏', '\\b重开\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '检查世界状态词库更新', '检查 Plus 和完整游戏语言表版本', '只检查文件变化，不应用更新', '^检查世界状态词库更新$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '更新世界状态词库', '更新 Plus 和完整游戏语言表', '增量下载、验证并应用统一游戏词库', '^更新世界状态词库$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '翻译', '获取物品对应翻译', '输入需要翻译的中文/英文，进行对应的转换', '(?i)\\b(翻译 (.*))\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '结合仪式', '今日圣殿结合仪式目标', '用于获取今日圣殿结合仪式目标，查看出没任务，可用指令「结合仪式|结合|结合目标|大黄脸」', '\\b(结合仪式|结合|结合目标|大黄脸)\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '地球赏金', '查看地球平原赏金', '可用指令：希图斯赏金、地球赏金、地球平原赏金。返回当前任务及候选奖励池图片。', '^(希图斯赏金|地球赏金|地球平原赏金)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '金星赏金', '查看金星平原赏金', '可用指令：索拉里斯赏金、金星赏金、金星平原赏金。返回当前任务及候选奖励池图片。', '^(索拉里斯赏金|金星赏金|金星平原赏金)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '火卫二赏金', '查看火卫二平原赏金', '可用指令：英择谛赏金、火卫二赏金、火卫二平原赏金、火星赏金。返回当前任务及候选奖励池图片。', '^(英择谛赏金|火卫二赏金|火卫二平原赏金|火星赏金)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '扎里曼赏金', '查看坚守者赏金', '可用指令：坚守者赏金、扎里曼赏金。返回当前任务、挑战条件及候选奖励池图片。', '^(坚守者赏金|扎里曼赏金)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '圣所赏金', '查看解剖圣所赏金', '可用指令：科纬兽赏金、科维兽赏金、圣所赏金、解刨圣所赏金、解剖圣所赏金。返回当前任务、挑战条件及候选奖励池图片。', '^(科纬兽赏金|科维兽赏金|圣所赏金|解刨圣所赏金|解剖圣所赏金)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '1999赏金', '查看六人组赏金', '可用指令：六人组赏金、1999赏金。返回当前任务、协助角色、挑战条件及候选奖励池图片。', '^(六人组赏金|1999赏金)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '赏金', '查看全部六类赏金', '汇总显示地球赏金、金星赏金、火卫二赏金、扎里曼赏金、圣所赏金、1999赏金。', '^赏金$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '排行', '查看每日成交排行榜', '主命令:排行战甲/武器/武器P/赋能/P卡/MOD 副命令：加权/最低/最高/成交量、满级/0级、反向、-页码、每页条数（1–100，单榜默认10）。例：排行P卡 满级 反向 最高；排行战甲 成交量 每页20 -2。', '^排行(.*)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '走势', '查看物品成交价格走势', '走势 物品名：默认90天；添加48H、48小时或近期查看48小时；有等级的物品默认0级，支持满级或N级。例：走势 协议覆盖；走势碎裂满级48H。发送走势 帮助查看用法。', '^走势(.*)$', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (3, '天赋', '选择人生重开的天赋', '开始人生重开后选择天赋，使用「天赋 1 2 3」的格式来选择天赋\n使用一个空格隔开选择的天赋', '\\b^天赋\\s+(\\S+)(?:\\s+\\S+)*', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (3, '分配', '为人生重开分配属性', '选择完天赋后，使用「分配 颜值 智力 体质 家境」的格式来分配属性\n使用一个空格隔开选择的属性', '\\b^分配\\s+(\\S+)(?:\\s+\\S+)*', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (3, '随机', '随机获取属性', '选择完天赋后，使用「随机」来获取随机属性', '\\b随机\\b', 1, 0, NOW());
INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (3, '继续', '继续人生重开游戏', '完成属性分配后，使用「继续 继续的步数」来进行快速重开人生\n也可以使用「继续」进行下一步人生', '\\b^继续(\\s+\\d+)?\\b', 1, 0, NOW());

INSERT INTO `bot_directives` (`category_id`, `directive_name`, `description`, `detail`, `regex`, `enable`, `del_status`, `create_time`) VALUES (2, '我的仲裁', '查看保存的仲裁记录', '发送「我的仲裁」查看自己的仲裁记录。翻页：我的仲裁 第2页，也可发送「我的仲裁 2」。按编号查看：「仲裁分析 #35」或「仲裁分析 #35 详情」(图片中#后的数字即为编号)。', CONCAT('^我的仲裁(?:', CHAR(92 USING utf8mb4), 's+(.*))?$'), 1, 0, NOW());

SET FOREIGN_KEY_CHECKS = 1;