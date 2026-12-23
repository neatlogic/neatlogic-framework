/*
 *
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *
 */

package neatlogic.module.framework.startup;

import neatlogic.framework.documentonline.util.DocumentOnlineManager;
import neatlogic.framework.startup.StartupBase;
import org.springframework.stereotype.Component;

@Component
public class DocumentOnlineInitializeIndexHandler extends StartupBase {

    @Override
    public String getName() {
        return "nmfs.documentonlineinitializeindexhandler.getname";
    }

    @Override
    public int executeForAllTenant() {
        // 启动时使用默认的外置文档加载和回退逻辑。
        DocumentOnlineManager.LoadDocumentsOutsideWar();
        return 1;
    }

    @Override
    public int sort() {
        return 10;
    }
}
