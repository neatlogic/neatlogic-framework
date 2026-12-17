package neatlogic.framework.dto;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SimplePropertyPreFilter;
import neatlogic.framework.common.util.RC4Util;
import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.*;

/** 验证电话号码明文读取、密文取值及 JSON 契约，不依赖应用或数据库。 */
public class UserPhoneEncryptionTest {
    private static final String PHONE = "13800138000";

    /** 兼容 RC4 的历史前缀，重复读取不得改变持久化原值。 */
    @Test
    public void shouldReadCipherAsPlainWithoutChangingStoredValue() {
        String cipher = RC4Util.encrypt(PHONE);
        for (String value : new String[]{cipher, "RC4:" + cipher.substring(5), "{ENCRYPTED}" + cipher.substring(5)}) {
            UserVo user = new UserVo();
            user.setPhone(value);
            assertEquals(PHONE, user.getPhone());
            assertEquals(PHONE, user.getPhone());
            assertEquals(value, user.getPhoneCipher());
        }
    }

    /** 构造器赋值与 setter 赋值应采用相同的读取契约。 */
    @Test
    public void shouldDecryptPhoneProvidedByConstructor() {
        String cipher = RC4Util.encrypt(PHONE);
        UserVo user = new UserVo("user-uuid", "user-id", "user-name", cipher, null, 1);
        assertEquals(PHONE, user.getPhone());
        assertEquals(cipher, user.getPhoneCipher());
    }

    /** 多次取入库密文时，保留 DTO 内的原始明文，读取接口仍能正常返回号码。 */
    @Test
    public void shouldEncryptPlainPhoneWithoutChangingField() throws Exception {
        UserVo user = new UserVo();
        user.setPhone(PHONE);
        String cipher = RC4Util.encrypt(PHONE);
        assertEquals(cipher, user.getPhoneCipher());
        assertEquals(PHONE, user.getPhone());
        assertEquals(cipher, user.getPhoneCipher());
        // getPhone() 会透明解密，直接检查字段才能发现取密文时意外回写的问题。
        Field phone = UserVo.class.getDeclaredField("phone");
        phone.setAccessible(true);
        assertEquals(PHONE, phone.get(user));
    }

    /** 空值与空白号码在读取和入库时均保持原样。 */
    @Test
    public void shouldPreserveBlankValues() {
        UserVo user = new UserVo();
        for (String value : new String[]{null, "", " \t "}) {
            user.setPhone(value);
            assertEquals(value, user.getPhone());
            assertEquals(value, user.getPhoneCipher());
        }
    }

    /** 使用真实 Fastjson 处理电话属性，密文辅助属性不得暴露或从 JSON 注入。 */
    @Test
    public void shouldSerializePlainPhoneAndIgnoreCipherProperty() {
        String cipher = RC4Util.encrypt(PHONE);
        UserVo user = new UserVo();
        user.setPhone(cipher);
        // 仅选电话属性，隔离父类中与当前字段无关的国际化及分页 getter。
        String json = JSON.toJSONString(user, new SimplePropertyPreFilter(UserVo.class, "phone", "phoneCipher"));
        JSONObject result = JSON.parseObject(json);
        assertEquals(PHONE, result.getString("phone"));
        assertFalse(result.containsKey("phoneCipher"));
        assertFalse(json.contains(cipher));
        assertEquals(cipher, user.getPhoneCipher());

        JSONObject input = new JSONObject();
        input.put("phone", PHONE);
        input.put("phoneCipher", "ignored");
        UserVo parsed = JSON.parseObject(input.toJSONString(), UserVo.class);
        assertEquals(PHONE, parsed.getPhone());
        // 入库值应由请求中的 phone 生成，忽略外部传入的 phoneCipher。
        assertEquals(cipher, parsed.getPhoneCipher());
    }
}
