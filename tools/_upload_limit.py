import pathlib

ROOT = pathlib.Path(r"R:\SuperStarWebService")
RES = ROOT / "backend/src/main/resources"

# 1) 放宽上传体积
p = RES / "application.yml"
s = p.read_text(encoding="utf-8")
if "multipart" not in s:
    s = s.replace("spring:\n", """spring:
  servlet:
    multipart:
      max-file-size: 80MB
      max-request-size: 90MB
""", 1)
    p.write_text(s, encoding="utf-8")
    print("application.yml 放宽上传限制")

# 2) 友好的错误提示
p = ROOT / "backend/src/main/java/com/superstar/web/controller/FaceController.java"
s = p.read_text(encoding="utf-8")
if "MaxUploadSizeExceededException" not in s:
    s = s.replace("    @GetMapping(\"/status\")",
'''    /** 上传太大时给一句人话，而不是 500 堆栈。 */
    @org.springframework.web.bind.annotation.ExceptionHandler(
            org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public Map<String, Object> tooLarge(Exception e) {
        return Map.of("ok", false,
                "error", "文件太大（上限 80MB）。照片一般 1~5MB 就够，建议先压缩或直接传 .y4m");
    }

    @GetMapping("/status")''', 1)
    p.write_text(s, encoding="utf-8")
    print("FaceController 加大文件提示")
