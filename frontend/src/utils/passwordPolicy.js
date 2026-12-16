/**
 * 前后端统一的密码规则：8–64 位，同时包含大写字母、小写字母和数字；
 * 仅允许字母、数字与 @$!%*?&（与 AuthController / AdminController 一致）。
 */
export const PASSWORD_PATTERN = /^(?=.*[a-z])(?=.*[A-Z])(?=.*\d)[A-Za-z\d@$!%*?&]{8,64}$/;

export const PASSWORD_RULE_SHORT = '8–64 位，需同时包含大写字母、小写字母和数字';
export const PASSWORD_RULE_HINT = `${PASSWORD_RULE_SHORT}；可用符号：@$!%*?&`;
export const PASSWORD_INVALID_MESSAGE = '密码需为 8–64 位，且同时包含大写字母、小写字母和数字';
export const PASSWORD_PLACEHOLDER = '请输入密码（8–64 位，含大小写字母和数字）';
export const INVITE_CODE_PLACEHOLDER = '邀请码（开启注册门禁时必填）';
export const INVITE_CODE_HINT = '未开启注册门禁时可留空；开启后必须填写有效邀请码。';

export function isValidPassword(password) {
  return typeof password === 'string' && PASSWORD_PATTERN.test(password);
}
