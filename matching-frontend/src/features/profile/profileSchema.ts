import { z } from 'zod';

/**
 * Schema kiểm tra dữ liệu khớp 100% với ProfileDto.UpdateProfileRequest ở Backend.
 */
export const updateProfileSchema = z.object({
  displayName: z
    .string()
    .trim()
    .min(1, 'Tên hiển thị không được để trống')
    .max(80, 'Tên hiển thị tối đa 80 ký tự'),
  age: z
    .number({ message: 'Vui lòng nhập tuổi hợp lệ' })
    .int()
    .min(18, 'Tuổi phải từ 18 trở lên')
    .max(99, 'Tuổi không vượt quá 99'),
  gender: z.enum(['MALE', 'FEMALE', 'OTHER']),
  interestedIn: z.enum(['MALE', 'FEMALE', 'ALL']),
  bio: z.string().max(500, 'Giới thiệu tối đa 500 ký tự').optional(),
  interests: z.string().max(300, 'Sở thích tối đa 300 ký tự').optional(),
  avatarUrl: z.string().max(300, 'Đường dẫn ảnh tối đa 300 ký tự').optional(),
});

export type UpdateProfileFormValues = z.infer<typeof updateProfileSchema>;
