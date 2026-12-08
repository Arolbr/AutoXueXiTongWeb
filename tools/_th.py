import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\browser.py")
s = p.read_text(encoding="utf-8")

if "\nimport threading" not in s:
    s = s.replace("import time", "import threading\nimport time", 1)

s = s.replace(
    "FACE_LOCK = threading.Lock()   # 人脸核验串行：一次只处理一个泳道      # 检测到人脸的那张标签页，桥接层优先用它截图",
    "FACE_LOCK = threading.Lock()   # 人脸核验串行：一次只处理一个泳道", 1)
s = s.replace("FACE_PLAYER = None\n",
              "FACE_PLAYER = None      # 检测到人脸的那张标签页，桥接层优先用它截图\n", 1)
p.write_text(s, encoding="utf-8")
print("已补 threading 导入")
