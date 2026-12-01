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

package neatlogic.framework.documentonline.dto;

import com.alibaba.fastjson.annotation.JSONField;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.restful.annotation.EntityField;
import org.apache.commons.lang3.StringUtils;

import java.io.Serializable;
import java.util.Objects;

public class DocumentOnlineConfigVo implements Serializable {

    private static final long serialVersionUID = -928973151356839787L;
    @EntityField(name = "common.filepath", type = ApiParamType.STRING)
    private String filePath;
    @EntityField(name = "common.modulegroup", type = ApiParamType.STRING)
    private String moduleGroup;
    @EntityField(name = "common.menu", type = ApiParamType.STRING)
    private String menu;
    @EntityField(name = "common.anchorpoint", type = ApiParamType.STRING)
    private String anchorPoint;
    private Boolean primary;
    @EntityField(name = "common.source", type = ApiParamType.STRING)
    private String source;

    @JSONField(serialize = false)
    private boolean isUsed;

    public DocumentOnlineConfigVo() {}

    public DocumentOnlineConfigVo(DocumentOnlineConfigVo configVo) {
        this.filePath = configVo.getFilePath();
        this.moduleGroup = configVo.getModuleGroup();
        this.menu = configVo.getMenu();
        this.anchorPoint = configVo.getAnchorPoint();
        this.primary = configVo.getPrimary();
        this.source = configVo.getSource();
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public String getModuleGroup() {
        return moduleGroup;
    }

    public void setModuleGroup(String moduleGroup) {
        this.moduleGroup = moduleGroup;
    }

    public String getMenu() {
        if (menu == null) {
            menu = StringUtils.EMPTY;
        }
        return menu;
    }

    public void setMenu(String menu) {
        this.menu = menu;
    }

    public String getAnchorPoint() {
        return anchorPoint;
    }

    public void setAnchorPoint(String anchorPoint) {
        this.anchorPoint = anchorPoint;
    }

    public Boolean getPrimary() {
        return primary;
    }

    public void setPrimary(Boolean primary) {
        this.primary = primary;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DocumentOnlineConfigVo)) return false;
        DocumentOnlineConfigVo that = (DocumentOnlineConfigVo) o;
        return Objects.equals(filePath, that.filePath)
                && Objects.equals(moduleGroup, that.moduleGroup)
                && getMenu().equals(that.getMenu());
    }

    @Override
    public int hashCode() {
        return Objects.hash(filePath, moduleGroup, getMenu());
    }

    public boolean isUsed() {
        return isUsed;
    }

    public void setUsed(boolean used) {
        isUsed = used;
    }
}
