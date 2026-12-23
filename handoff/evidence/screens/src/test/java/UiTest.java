import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,manifest=Config.NONE,qualifiers="land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UiTest {
 @Test public void testPreview() throws Exception {System.out.println(android.graphics.Bitmap.createBitmap(800,480,android.graphics.Bitmap.Config.ARGB_8888));}
}
