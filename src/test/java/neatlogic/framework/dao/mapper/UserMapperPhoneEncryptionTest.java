package neatlogic.framework.dao.mapper;

import neatlogic.framework.common.util.RC4Util;
import neatlogic.framework.dto.UserVo;
import org.apache.ibatis.builder.xml.XMLMapperEntityResolver;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.parsing.XPathParser;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.Test;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;

/** 使用生产 XML 和真实 MyBatis 参数处理器验证入库原值，防止 getter 解密后落库。 */
public class UserMapperPhoneEncryptionTest {
    /** 明文调用者保持原值，保存接口产生的密文应原样绑定到 JDBC。 */
    @Test
    public void bindPhoneCipherForInsertAndUpdate() throws Exception {
        try (InputStream input = UserMapper.class.getResourceAsStream("UserMapper.xml")) {
            XPathParser parser = new XPathParser(input, true, null, new XMLMapperEntityResolver());
            for (String id : new String[]{"insertUser", "updateUser"}) {
                for (String value : new String[]{"13800138000", RC4Util.encrypt("13800138000"), null, "", "  "}) {
                    Configuration config = new Configuration();
                    UserVo user = new UserVo("uuid");
                    user.setId(1L);
                    user.setUserName("phone-test");
                    user.setPhone(value);
                    org.apache.ibatis.mapping.SqlSource source = new XMLLanguageDriver().createSqlSource(config, parser.evalNode("/mapper/*[@id='" + id + "']"), UserVo.class);
                    BoundSql bound = source.getBoundSql(user);
                    Map<Integer, Object> parameters = new HashMap<>();
                    PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{PreparedStatement.class}, (proxy, method, args) -> {
                        if (method.getName().startsWith("set")) parameters.put((Integer) args[0], method.getName().equals("setNull") ? null : args[1]);
                        return null;
                    });
                    MappedStatement mapped = new MappedStatement.Builder(config, id, source, SqlCommandType.UPDATE).build();
                    new DefaultParameterHandler(mapped, user, bound).setParameters(statement);
                    int index = -1;
                    for (int i = 0; i < bound.getParameterMappings().size(); i++) {
                        if (bound.getParameterMappings().get(i).getProperty().equals("phoneCipher")) index = i + 1;
                    }
                    assertTrue(index > 0);
                    assertTrue(parameters.containsKey(index));
                    assertEquals(value, parameters.get(index));
                }
            }
        }
    }
}
