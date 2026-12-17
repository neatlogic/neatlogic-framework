package neatlogic.framework.dao.mapper;

import neatlogic.framework.common.util.RC4Util;
import neatlogic.framework.dto.UserVo;
import org.apache.ibatis.builder.xml.XMLMapperEntityResolver;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.parsing.XPathParser;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.Test;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

/** 使用生产 XML 和真实 MyBatis 参数处理器验证电话号码加密入库。 */
public class UserMapperPhoneEncryptionTest {
    /** 普通写入绑定一次，LDAP 新增和重复键更新必须分别绑定相同的入库值。 */
    @Test
    public void bindPhoneCipherForInsertAndUpdate() throws Exception {
        try (InputStream input = UserMapper.class.getResourceAsStream("UserMapper.xml")) {
            XPathParser parser = new XPathParser(input, true, null, new XMLMapperEntityResolver());
            String plain = "13800138000";
            String cipher = RC4Util.encrypt(plain);
            for (String id : new String[]{"insertUser", "updateUser", "insertUserForLdap"}) {
                int count = "insertUserForLdap".equals(id) ? 2 : 1;
                for (String value : new String[]{plain, cipher, "RC4:" + cipher.substring(5), "{ENCRYPTED}" + cipher.substring(5), null, "", "  "}) {
                    UserVo user = new UserVo("uuid");
                    user.setId(1L);
                    user.setUserName("phone-test");
                    user.setPhone(value);
                    String expected = plain.equals(value) ? cipher : value;
                    assertEquals(id, Collections.nCopies(count, expected), bindPhones(parser, id, user));
                }
            }
        }
    }

    /** 同一批次混合不同号码、已有密文和空值，逐行核对 JDBC 参数顺序及重复键更新来源。 */
    @Test
    public void bindPhoneCipherForEachBatchUser() throws Exception {
        try (InputStream input = UserMapper.class.getResourceAsStream("UserMapper.xml")) {
            XPathParser parser = new XPathParser(input, true, null, new XMLMapperEntityResolver());
            String cipher = RC4Util.encrypt("13700137000");
            List<UserVo> users = new ArrayList<>();
            for (String phone : new String[]{"13800138000", cipher, null, "", "  ", "13900139000"}) {
                UserVo user = new UserVo("uuid-" + users.size());
                user.setId(users.size() + 1L);
                user.setUserName("phone-test-" + users.size());
                user.setPhone(phone);
                users.add(user);
            }
            List<String> expected = Arrays.asList(RC4Util.encrypt("13800138000"), cipher, null, "", "  ", RC4Util.encrypt("13900139000"));
            assertEquals(expected, bindPhones(parser, "batchInsertUser", Collections.singletonMap("list", users)));
        }
    }

    /** 解析生产 SQL 并收集实际绑定的号码，包括 foreach 展开后的每个 item.phoneCipher。 */
    private List<Object> bindPhones(XPathParser parser, String id, Object parameter) throws Exception {
        Configuration config = new Configuration();
        SqlSource source = new XMLLanguageDriver().createSqlSource(config, parser.evalNode("/mapper/*[@id='" + id + "']"),
                parameter instanceof UserVo ? UserVo.class : Map.class);
        BoundSql bound = source.getBoundSql(parameter);
        if ("batchInsertUser".equals(id)) {
            // 重复键更新必须复用待插入行的密文。
            assertTrue(bound.getSql().replaceAll("\\s+", "").contains("phone=values(phone)"));
        }
        Map<Integer, Object> parameters = new HashMap<>();
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
            if (method.getName().startsWith("set")) parameters.put((Integer) args[0], method.getName().equals("setNull") ? null : args[1]);
            return null;
        });
        SqlCommandType type = "updateUser".equals(id) ? SqlCommandType.UPDATE : SqlCommandType.INSERT;
        MappedStatement mapped = new MappedStatement.Builder(config, id, source, type).build();
        new DefaultParameterHandler(mapped, parameter, bound).setParameters(statement);
        List<Object> phones = new ArrayList<>();
        for (int i = 0; i < bound.getParameterMappings().size(); i++) {
            String property = bound.getParameterMappings().get(i).getProperty();
            if ("phoneCipher".equals(property) || property.endsWith(".phoneCipher")) {
                assertTrue(parameters.containsKey(i + 1));
                phones.add(parameters.get(i + 1));
            }
        }
        return phones;
    }
}
