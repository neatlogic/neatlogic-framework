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

import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.restful.annotation.EntityField;

import java.io.Serializable;
import java.util.List;

public class DocumentOnlineVo implements Serializable {

    private static final long serialVersionUID = -928973151322839787L;

    @EntityField(name = "common.filename", type = ApiParamType.STRING)
    private String fileName;
    @EntityField(name = "common.filepath", type = ApiParamType.STRING)
    private String filePath;
    @EntityField(name = "common.upwardnamelist", type = ApiParamType.JSONARRAY)
    private List<String> upwardNameList;
    @EntityField(name = "common.content", type = ApiParamType.STRING)
    private String content;
    @EntityField(name = "common.anchorpoint", type = ApiParamType.STRING)
    private String anchorPoint;
    @EntityField(name = "common.configlist", type = ApiParamType.JSONARRAY)
    private List<DocumentOnlineConfigVo> configList;
    @EntityField(name = "common.prefix", type = ApiParamType.STRING)
    private Integer prefix;
    private List<DocumentOnlineVo> relatedDocumentList;

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public List<String> getUpwardNameList() {
        return upwardNameList;
    }

    public void setUpwardNameList(List<String> upwardNameList) {
        this.upwardNameList = upwardNameList;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getAnchorPoint() {
        return anchorPoint;
    }

    public void setAnchorPoint(String anchorPoint) {
        this.anchorPoint = anchorPoint;
    }

    public List<DocumentOnlineConfigVo> getConfigList() {
        return configList;
    }

    public void setConfigList(List<DocumentOnlineConfigVo> configList) {
        this.configList = configList;
    }

    public Integer getPrefix() {
        return prefix;
    }

    public void setPrefix(Integer prefix) {
        this.prefix = prefix;
    }

    /** 返回正文中引用的帮助文档。 */
    public List<DocumentOnlineVo> getRelatedDocumentList() {
        return relatedDocumentList;
    }

    /** 设置按正文引用顺序去重后的帮助文档。 */
    public void setRelatedDocumentList(List<DocumentOnlineVo> relatedDocumentList) {
        this.relatedDocumentList = relatedDocumentList;
    }
}
