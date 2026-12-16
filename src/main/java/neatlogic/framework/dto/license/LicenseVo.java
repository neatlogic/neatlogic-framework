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

package neatlogic.framework.dto.license;

import com.alibaba.fastjson.annotation.JSONField;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.common.constvalue.ApiParamType;
import neatlogic.framework.common.util.ModuleUtil;
import neatlogic.framework.dto.module.ModuleVo;
import neatlogic.framework.restful.annotation.EntityField;
import neatlogic.framework.util.LicenseUtil;
import org.apache.commons.lang3.StringUtils;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class LicenseVo implements Serializable {
    @Serial
    private static final long serialVersionUID = -6838171580022855520L;
    @EntityField(name = "nfd.licensevo.entityfield.name.dburl", type = ApiParamType.STRING)
    private String dbUrl;
    @EntityField(name = "nfd.licensevo.entityfield.name.purchaser", type = ApiParamType.STRING)
    private String purchaser;
    @EntityField(name = "common.createdate", type = ApiParamType.LONG)
    private Long createDate;
    @EntityField(name = "nfd.licensevo.entityfield.name.expirationdate", type = ApiParamType.LONG)
    private Long expirationDate;
    @EntityField(name = "nfd.licensevo.entityfield.name.enddate", type = ApiParamType.LONG)
    private Long endDate;
    @EntityField(name = "nfd.licensevo.entityfield.name.graceperiod", type = ApiParamType.INTEGER)
    private int gracePeriod;
    @JSONField(serialize = false)
    private List<String> modules;
    @EntityField(name = "nfd.licensevo.entityfield.name.modules", type = ApiParamType.JSONARRAY)
    private List<ModuleVo> moduleList;
    @EntityField(name = "common.isexpired", type = ApiParamType.BOOLEAN)
    private Boolean isExpired;
    @EntityField(name = "nfd.licensevo.entityfield.name.isend", type = ApiParamType.BOOLEAN)
    private Boolean isEnd;
    @EntityField(name = "nfd.licensevo.entityfield.name.isvalid", type = ApiParamType.BOOLEAN)
    private Boolean isValid;
    @EntityField(name = "模块规则", type = ApiParamType.JSONOBJECT)
    private List<LicenseModuleVo> modulesPolicy;

    public Boolean getIsValid() {
        //dbUrl只比对问号前面的部分
        return StringUtils.isNotBlank(dbUrl) && isSameJdbcUrlMainPartIgnoreCase(Config.DB_URL(),dbUrl);
    }

    private static String getJdbcUrlMainPart(String url) {
        if (url == null) {
            return null;
        }

        int index = url.indexOf('?');
        return index >= 0 ? url.substring(0, index) : url;
    }

    public static boolean isSameJdbcUrlMainPartIgnoreCase(String url1, String url2) {
        String mainPart1 = getJdbcUrlMainPart(url1);
        String mainPart2 = getJdbcUrlMainPart(url2);
        if (mainPart1 == null || mainPart2 == null) {
            return false;
        }
        return mainPart1.equalsIgnoreCase(mainPart2);
    }

    public Long getEndDate() {
        if(expirationDate != null) {
            return expirationDate + (long) gracePeriod * 24 * 60 * 60 * 1000;
        }
        return null;
    }


    public Boolean getIsExpired() {
        return expirationDate != null && expirationDate < System.currentTimeMillis();
    }

    public Boolean getIsEnd() {
        return expirationDate != null && expirationDate + (long) gracePeriod * 24 * 60 * 60 * 1000 < System.currentTimeMillis();
    }

    public Long getCreateDate() {
        return createDate;
    }

    public void setCreateDate(Long createDate) {
        this.createDate = createDate;
    }

    public String getDbUrl() {
        return dbUrl;
    }

    public void setDbUrl(String dbUrl) {
        this.dbUrl = dbUrl;
    }

    public String getPurchaser() {
        return purchaser;
    }

    public void setPurchaser(String purchaser) {
        this.purchaser = purchaser;
    }

    public Long getExpirationDate() {
        return expirationDate;
    }

    public void setExpirationDate(Long expirationDate) {
        this.expirationDate = expirationDate;
    }

    public int getGracePeriod() {
        return gracePeriod;
    }

    public void setGracePeriod(int gracePeriod) {
        this.gracePeriod = gracePeriod;
    }

    public List<String> getModules() {
        return modules;
    }

    public List<ModuleVo> getModuleList() {
        List<ModuleVo> moduleList = new ArrayList<>();
        for (String module : modules) {
            moduleList.add(ModuleUtil.getModuleById(module));
        }
        return moduleList;
    }

    public void setModules(List<String> modules) {
        this.modules = modules;
    }

    public List<LicenseModuleVo> getModulesPolicy() {
        return modulesPolicy;
    }

    public void setModulesPolicy(List<LicenseModuleVo> modulesPolicy) {
        this.modulesPolicy = modulesPolicy;
    }

    public static void main(String[] args) {
        System.out.println(LicenseUtil.deLicense("GssC9yZ8aTjJOWw2rIA9Q3I4gRtPSE/u5qZi7mFXo4Omyj+WlR6L0CDSyWneBxFQxFuStxrrHQnDXTuYhm5ScpfNLe6r2qRmMT7CQEw+56gi9J2wTUoG7y59BpeGkhRxkEWsSVfdHwW7pFXrvJIaMmqxfY6icOWPpUZjRV88wJWsRtklJkKQfI1athwsMo76EtiqXDj5U2D/8LeIq4gX7HV/WEkGh3VhESrDPp7agM/KFYe6M02FdBXqX7faiCjkgPW+UsuVRJA2j+rvVqTBmPdhkmihbh7hAkTRP8fYTUSb/XwHVVud3qXgxlcPVx8UC+nF7VcMlC0ELUjSR5Szijn3KJGLMlVqJpC9CfZeJyvirrp9l4/XpIs8WwA9e5JoX5vpeEl7LpXHWGpKmkmBSafDs7jhpTw0/bS5QDsGAIcUWfwtubB3UjjkbNqY5CJahm/49mjnCC56D7bDpLxdvaVW7jpZZKrvH0JQit1z3DhbjimuR8O+4KmB4gh+hd05EBX9t9esMcgjDYRwa3GO6csE/aEvIsFWxF2FNOSG8cz4/hqFGAR0mhNTr9hQ4CEg08v3xSeLFd14Rc3uxkKtJgLNNK5cHzvZ6tuVo22wJ9GPanVIi6zy9RBTGIlyxW08A2pJIO+v9AP5jYZ1bHkOP4d/c31KAQNY8AUFENOmtlsl+N2ZMNnzfFSUXgLfVc/JwaL5QmgbQ6xESWShcmQamI0KPsNUBlesGpNXDd7kGj0u+0qsLYJ3YBGZFpSa42iA6XXX2GS+MDrLzn8o8J0Tqsfv7rBu2xQLaVsBhpeXbfr56qIRffU0hKd8VwdUS5psxGWCQYzHUPKf2x5WwZwZV5SugQ7jzxTmAfGn+J6RTTd0yIDkbydZJZCFN8LZvIYB8q2e2YHhvOO+4m+bs5QJqcBdeniWpv6+ijtBwtq+qoSK0d3H/geNGnnN95N5r8jWTPwetBje1OFcnRe/spejSAeSsTpwnJOlcI8p24XqIZ6de+Syvu4WHGPdJY0/YlncZjLkLX5SD2/F04tcwRWikpkqBS143IYHSZHTiDr2RYt7Bn+Kr0DYfIaydxCb7dIVMQ7qsApE+d+ROuur6lLoWcQjd4mSHdn6v88ZFr8RCHcrtp1othTETTRpGcgW/MQWMkFlLbplm/hz2FYeOY2Xpqm/g/m6sZdz4GEv+Z8bbEKweSDI+8dNfELSmge1vHTc53PVmw1rbF/HU8sLb+vlhgg3c/XbKRoAWE1NnxxpT/ZNf9wlEEc3DXxSEEiqDqYzWsnfpzJeyWu4nE6tpHOgB4y/n/+c7FbVFG9RkAqNn4C4K+ktEDbfpAwtS91ioBSZlljIYb/0AL0j2DpGBHXNJjVlSXKDlkT0XmIsnZvYBD5KDFGc2likzjFQj1wpKF3aIjrDpsC22GC8mJoESVljAAUAGFwGVmzZIHz+++TDx41vkS/x9X1Kcjfe/oC2QA9wH6Y24e5jAKLjQFlMJRy+ZkUHSPFYa0jl+yDHTmDfn2ekRgt+oiB1Bw5qvNH19MiUbTlO8jm3CR/ilpZmWWEPaVbDJOd3B77TkPRX8ED6mAs2lqGIDuHB8YVco92AcJv0OJf/0e4esObtd3lAbgXyeYOvpkiYhFQBx8UV5v9o2LSwM/RmTouJyG6WhvGbVPe3G2SdPqWHekgfjTjI4QFu8NOhOUZS7BVUT42V946ffUc=#A+imXV5r4wmpbCcjPZG3TDb0EscLCqejFcdDnJ3x1cBR7ijM7EnTrJjLkVJCEDhoAMEvavxde2+ZCkLPZg4frTdEaRvJ4768Cx0D7tB2xbFSGtZkMEQoktnK8Rl4ar0s1N2FcBE4JPXKmwJAAeO/DrACn4q+i+Dm6Rfkh8Z7s7Q=",Config.LICENSE_PK()).getDbUrl());
    }
}
