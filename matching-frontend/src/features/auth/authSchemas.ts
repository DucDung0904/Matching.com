import { z } from 'zod';

/**
 * Schema kiểm tra dữ liệu khớp 100% với ràng buộc Jakarta Validation của AuthDtos.java ở Backend.
 */
export const loginSchema = z.object({
  username: z.string().trim().min(1, 'Vui lòng nhập tên đăng nhập'),
  password: z.string().min(1, 'Vui lòng nhập mật khẩu'),
});

export type LoginFormValues = z.infer<typeof loginSchema>;

export const registerSchema = z.object({
  username: z
    .string()
    .trim()
    .min(3, 'Tên đăng nhập phải từ 3 đến 50 ký tự')
    .max(50, 'Tên đăng nhập tối đa 50 ký tự'),
  email: z
    .string()
    .trim()
    .email('Địa chỉ email không đúng định dạng')
    .max(100, 'Email tối đa 100 ký tự'),
  password: z
    .string()
    .min(4, 'Mật khẩu phải có tối thiểu 4 ký tự')
    .max(72, 'Mật khẩu tối đa 72 ký tự'),
  displayName: z
    .string()
    .trim()
    .min(1, 'Vui lòng nhập tên hiển thị')
    .max(80, 'Tên hiển thị tối đa 80 ký tự'),
  age: z
    .number({ message: 'Vui lòng nhập tuổi hợp lệ' })
    .int()
    .min(18, 'Tuổi phải từ 18 trở lên')
    .max(99, 'Tuổi không vượt quá 99'),
  gender: z.enum(['MALE', 'FEMALE', 'OTHER']),
  interestedIn: z.enum(['MALE', 'FEMALE', 'ALL']),
  interests: z.string().max(300, 'Sở thích tối đa 300 ký tự').optional(),
  bio: z.string().max(500, 'Giới thiệu tối đa 500 ký tự').optional(),
  avatarUrl: z.string().max(300, 'Đường dẫn ảnh tối đa 300 ký tự').optional(),
});

export type RegisterFormValues = z.infer<typeof registerSchema>;
